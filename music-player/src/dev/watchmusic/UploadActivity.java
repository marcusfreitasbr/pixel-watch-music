package dev.watchmusic;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.IntentSender;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.Typeface;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;
import java.net.Inet4Address;

/**
 * "Add Music": while this screen is open, the watch serves an upload page on the Wi-Fi.
 * It shows the address to open on a computer or iPhone and the code the page asks for.
 * The screen stays on, and Wi-Fi is requested, because Wear OS turns Wi-Fi off when it's idle.
 * Once on Wi-Fi it leads with a QR code for a phone camera: the link carries the code, so the page connects at once.
 * "Use a computer" swaps in the address and code to type; "QR code" swaps back.
 */
public class UploadActivity extends Activity implements UploadServer.Listener {
    private TextView address, status, codeView, qrButton;
    private View info, qrPanel;
    private ImageView qrImage;
    private String host; // "192.168.x.y:8080" while on Wi-Fi, else null
    private boolean preferQr = true; // the QR leads; the address view shows without Wi-Fi or when chosen
    private UploadServer server;
    private ConnectivityManager connectivity;
    private boolean confirming; // the system delete dialog is showing over this screen
    private boolean serverRunning; // false if the port couldn't be opened: then there's no QR to offer

    private final ConnectivityManager.NetworkCallback wifi = new ConnectivityManager.NetworkCallback() {
        @Override
        public void onLinkPropertiesChanged(Network network, LinkProperties props) {
            for (LinkAddress a : props.getLinkAddresses()) {
                if (a.getAddress() instanceof Inet4Address) {
                    String h = a.getAddress().getHostAddress() + ":" + UploadServer.PORT;
                    runOnUiThread(() -> {
                        host = h;
                        updateQr();
                        address.setText(h);
                        address.setTextColor(Ui.LABEL);
                        if (status.getText().toString().startsWith("Waiting")) status.setText("Ready");
                    });
                    return;
                }
            }
        }

        @Override
        public void onLost(Network network) {
            runOnUiThread(() -> {
                host = null;
                updateQr();
                address.setText("No Wi-Fi");
                address.setTextColor(Ui.SECONDARY);
                status.setText("Waiting for Wi-Fi…");
            });
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        float dp = getResources().getDisplayMetrics().density;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); // the server lives as long as the screen
        connectivity = getSystemService(ConnectivityManager.class);

        FrameLayout screen = new FrameLayout(this);
        screen.setBackgroundColor(Color.BLACK);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setPadding(Math.round(24 * dp), 0, Math.round(24 * dp), 0);
        info = root;

        TextView title = text("Add Music", 14, Ui.PINK);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        root.addView(title);

        TextView hint = text("On the same Wi-Fi, open", 11, Ui.SECONDARY);
        hint.setPadding(0, Math.round(4 * dp), 0, 0);
        root.addView(hint);

        address = text("Connecting…", 13, Ui.SECONDARY);
        address.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        address.setSingleLine(true);
        root.addView(address);

        TextView codeLabel = text("Code", 11, Ui.SECONDARY);
        codeLabel.setPadding(0, Math.round(6 * dp), 0, 0);
        root.addView(codeLabel);

        server = new UploadServer(this, this); // it picks the code
        codeView = text(server.code(), 22, Ui.LABEL);
        codeView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        codeView.setLetterSpacing(0.15f);
        root.addView(codeView);

        status = text("Waiting for Wi-Fi…", 11, Ui.GREEN);
        status.setSingleLine(true);
        status.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        status.setPadding(0, Math.round(2 * dp), 0, 0);
        root.addView(status, new LinearLayout.LayoutParams(Math.round(120 * dp), -2));

        // Grey pill like the call screen's Silence; shown once there's an address to put in the code.
        qrButton = text("QR code", 12, Ui.LABEL);
        qrButton.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        qrButton.setPadding(Math.round(14 * dp), 0, Math.round(14 * dp), 0);
        qrButton.setVisibility(View.GONE);
        Ui.pressable(qrButton, Ui.pill(Ui.FILL, 12 * dp), () -> showQr(true));
        LinearLayout.LayoutParams ql = new LinearLayout.LayoutParams(-2, Math.round(24 * dp));
        ql.topMargin = Math.round(6 * dp);
        root.addView(qrButton, ql);
        screen.addView(root, new FrameLayout.LayoutParams(-1, -1));

        // The QR view: a hint, the code on a white card (scanners want dark on light), and the way to the address.
        LinearLayout qr = new LinearLayout(this);
        qr.setOrientation(LinearLayout.VERTICAL);
        qr.setGravity(Gravity.CENTER);
        qr.setVisibility(View.GONE);
        TextView scan = text("Scan with your phone", 11, Ui.SECONDARY);
        qr.addView(scan);
        qrImage = new ImageView(this);
        qrImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int pad = Math.round(4 * dp);
        qrImage.setPadding(pad, pad, pad, pad);
        qrImage.setBackground(Ui.pill(Color.WHITE, 10 * dp));
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(Math.round(108 * dp), Math.round(108 * dp));
        il.topMargin = Math.round(5 * dp);
        qr.addView(qrImage, il);
        TextView computer = text("Use a computer", 12, Ui.LABEL);
        computer.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        computer.setPadding(Math.round(14 * dp), 0, Math.round(14 * dp), 0);
        Ui.pressable(computer, Ui.pill(Ui.FILL, 12 * dp), () -> showQr(false));
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-2, Math.round(24 * dp));
        cl.topMargin = Math.round(6 * dp);
        qr.addView(computer, cl);
        qrPanel = qr;
        screen.addView(qr, new FrameLayout.LayoutParams(-1, -1));

        setContentView(screen);

        connectivity.requestNetwork(new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), wifi);
        try {
            server.start();
            serverRunning = true;
        } catch (IOException e) {
            Log.w(PlayerService.TAG, "can't start upload server", e);
            status.setText("Can't start: " + e.getMessage());
            status.setTextColor(Ui.RED);
        }
    }

    /** Chooses the QR view or the address and code. */
    private void showQr(boolean on) {
        preferQr = on;
        applyView();
    }

    /** The QR when it's preferred and there's an address to put in it; otherwise the address and code. */
    private void applyView() {
        boolean qr = preferQr && host != null && serverRunning;
        info.setVisibility(qr ? View.GONE : View.VISIBLE);
        qrPanel.setVisibility(qr ? View.VISIBLE : View.GONE);
    }

    /** Redraws the QR for the current address and code; hides it with no Wi-Fi. */
    private void updateQr() {
        qrButton.setVisibility(host == null || !serverRunning ? View.GONE : View.VISIBLE);
        applyView();
        if (host == null || !serverRunning) return;
        // The code goes after #, so the browser keeps it to itself: the page reads it and drops it from the address.
        QrCode qr = QrCode.encode("http://" + host + "/#code=" + server.code());
        int quiet = 2; // light modules around it; the white card's padding adds the rest
        int n = qr.size + 2 * quiet;
        int[] pixels = new int[n * n];
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                int my = y - quiet, mx = x - quiet;
                boolean dark = my >= 0 && mx >= 0 && my < qr.size && mx < qr.size && qr.modules[my][mx];
                pixels[y * n + x] = dark ? Color.BLACK : Color.WHITE;
            }
        }
        BitmapDrawable d = new BitmapDrawable(getResources(), Bitmap.createBitmap(pixels, n, n, Bitmap.Config.ARGB_8888));
        d.setFilterBitmap(false); // one pixel per module, scaled up with hard edges
        qrImage.setImageDrawable(d);
    }

    private TextView text(String s, float size, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    /** Leaving the screen ends the upload session, except while the delete confirmation is over it. */
    @Override
    protected void onStop() {
        super.onStop();
        if (!confirming) finish();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, android.content.Intent data) {
        confirming = false;
        status.setText(resultCode == RESULT_OK ? "Deleted" : "Not deleted");
    }

    @Override
    protected void onDestroy() {
        server.stop();
        Art.forgetMissing(); // uploads may have brought covers for songs that had none
        connectivity.unregisterNetworkCallback(wifi);
        super.onDestroy();
    }

    @Override
    public void onStatus(String s) {
        runOnUiThread(() -> {
            status.setText(s);
            showQr(false); // a phone got in: show what it's doing
        });
    }

    @Override
    public void onNewCode(String code) {
        runOnUiThread(() -> {
            codeView.setText(code);
            status.setText("Too many tries");
            updateQr();
            showQr(false);
        });
    }

    @Override
    public void onNeedsConfirm(PendingIntent request) {
        runOnUiThread(() -> {
            try {
                confirming = true;
                startIntentSenderForResult(request.getIntentSender(), 1, null, 0, 0, 0);
            } catch (IntentSender.SendIntentException e) {
                Log.w(PlayerService.TAG, "delete confirmation", e);
                confirming = false; // no dialog came up, so leaving the screen must still stop the server
                status.setText("Not deleted");
            }
        });
    }
}
