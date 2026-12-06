package dev.watchmusic;

import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.MediaStore;
import android.util.Log;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** The songs MediaStore has indexed on the watch (files pushed to /sdcard/Music), and views over them. */
final class Library {
    private static final Uri AUDIO = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL);
    /** A–Z ignoring case; names differing only in case stay separate. */
    private static final Comparator<String> NAME_ORDER =
            String.CASE_INSENSITIVE_ORDER.thenComparing(Comparator.naturalOrder());

    /** For {@link #songs}: no album filter. */
    static final long ANY_ALBUM = -1;

    static final class Track {
        final long id, durationMs;
        /** MediaStore's album id. Two albums with the same name (two artists' "Greatest Hits") have different ids. */
        final long albumId;
        final String title, artist, album;
        final int number, year;

        Track(long id, String title, String artist, String album, long albumId, int number, int year, long durationMs) {
            this.id = id;
            this.title = title;
            this.artist = artist;
            this.album = album;
            this.albumId = albumId;
            this.number = number;
            this.year = year;
            this.durationMs = durationMs;
        }

        Uri uri() {
            return ContentUris.withAppendedId(AUDIO, id);
        }
    }

    static final class Artist {
        final String name;
        final int albums;
        final Track first; // its cover stands for the artist

        Artist(String name, int albums, Track first) {
            this.name = name;
            this.albums = albums;
            this.first = first;
        }
    }

    static final class Album {
        final long id;
        final String name;
        int year; // the first year its songs give; 0 if none is tagged
        String artist; // "Various Artists" when the songs disagree
        int songs;
        Track first; // lowest track number: its cover stands for the album

        Album(Track t) {
            this.id = t.albumId;
            this.name = t.album;
            this.artist = t.artist;
            this.year = t.year;
            this.first = t;
        }
    }

    private Library() {}

    /** All music, in album order (artist, album, track number) so a queue plays albums through. */
    static List<Track> load(Context context) {
        List<Track> tracks = new ArrayList<>();
        String[] projection = {
                MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.TRACK, MediaStore.Audio.Media.YEAR,
                MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.ALBUM_ID,
        };
        try (Cursor c = context.getContentResolver().query(AUDIO, projection,
                MediaStore.Audio.Media.IS_MUSIC + " != 0", null, null)) {
            if (c == null) return tracks;
            while (c.moveToNext()) {
                tracks.add(new Track(c.getLong(0), orElse(c.getString(1), "Unknown Song"),
                        orElse(c.getString(2), "Unknown Artist"), orElse(c.getString(3), "Unknown Album"),
                        c.getLong(7),
                        c.getInt(4), // disc * 1000 + track, so it also orders multi-disc albums
                        c.getInt(5), c.getLong(6)));
            }
        } catch (SecurityException e) {
            Log.w(PlayerService.TAG, "no permission to read music", e);
        }
        tracks.sort(Comparator.<Track, String>comparing(t -> t.artist, NAME_ORDER)
                .thenComparing(t -> t.album, NAME_ORDER)
                .thenComparingLong(t -> t.albumId) // same-named albums don't interleave
                .thenComparingInt(t -> t.number)
                .thenComparing(t -> t.title, NAME_ORDER));
        return tracks;
    }

    /** Artists A–Z, with how many albums each has. */
    static List<Artist> artists(List<Track> all) {
        Map<String, Set<Long>> albums = new TreeMap<>(NAME_ORDER);
        Map<String, Track> first = new TreeMap<>(NAME_ORDER);
        for (Track t : all) {
            albums.computeIfAbsent(t.artist, k -> new HashSet<>()).add(t.albumId);
            first.putIfAbsent(t.artist, t); // all is in album order, so this opens their first album
        }
        List<Artist> out = new ArrayList<>();
        albums.forEach((name, set) -> out.add(new Artist(name, set.size(), first.get(name))));
        return out;
    }

    /** Albums A–Z, or one artist's albums oldest first when {@code artist} is set. */
    static List<Album> albums(List<Track> all, String artist) {
        Map<Long, Album> map = new LinkedHashMap<>(); // by id: same-named albums stay apart
        for (Track t : all) {
            if (artist != null && !artist.equals(t.artist)) continue;
            Album a = map.get(t.albumId);
            if (a == null) map.put(t.albumId, a = new Album(t));
            else if (!a.artist.equals(t.artist)) a.artist = "Various Artists";
            if (t.number < a.first.number) a.first = t;
            if (a.year == 0) a.year = t.year;
            a.songs++;
        }
        List<Album> out = new ArrayList<>(map.values());
        out.sort(Comparator.<Album, String>comparing(a -> a.name, NAME_ORDER)
                .thenComparing(a -> a.artist, NAME_ORDER)); // A–Z; same name: by artist
        // Oldest first, undated last. The sort is stable, so albums of the same year stay A–Z.
        if (artist != null) out.sort(Comparator.comparingInt(a -> a.year > 0 ? a.year : Integer.MAX_VALUE));
        return out;
    }

    /**
     * The songs of an album (track order), of an artist (album order), or all of them (A–Z by title).
     * {@code albumId} is a MediaStore album id, or {@link #ANY_ALBUM}.
     * This is also the play queue, so playing from a list carries on through that list.
     */
    static List<Track> songs(List<Track> all, String artist, long albumId) {
        List<Track> out = new ArrayList<>();
        for (Track t : all) {
            if ((artist == null || artist.equals(t.artist)) && (albumId == ANY_ALBUM || albumId == t.albumId)) out.add(t);
        }
        if (albumId != ANY_ALBUM) out.sort(Comparator.comparingInt(t -> t.number)); // compilations: by track, not artist
        else if (artist == null) out.sort(Comparator.comparing(t -> t.title, NAME_ORDER));
        return out;
    }

    private static String orElse(String s, String fallback) {
        return s == null || s.isEmpty() || MediaStore.UNKNOWN_STRING.equals(s) ? fallback : s;
    }
}
