package io.github.dreamgallery.idoly.localify;

import java.io.File;
import java.util.Locale;

public final class PhoneSubtitlePackTest {
    public static void main(String[] args) throws Exception {
        File archive = new File(args[0]);
        PhoneSubtitlePack.validate(archive);
        PhoneSubtitlePack.Track track = PhoneSubtitlePack.load(archive, "tel-test");
        if (track == null || !Locale.SIMPLIFIED_CHINESE.equals(track.locale)
                || !track.cues[0].text.equals("电话") || track.cues[1].start != 201)
            throw new AssertionError("Chinese phone track lost its cues or timing");
        if (PhoneSubtitlePack.nextCue(track.cues, 200) != 1 ||
                PhoneSubtitlePack.nextCue(track.cues, 600) != 2 ||
                PhoneSubtitlePack.nextCue(track.cues, 10) != 0)
            throw new AssertionError("Bad boundary or backward seek");
        PhoneSubtitlePack.Track original = PhoneSubtitlePack.load(archive, "tel-original");
        if (original == null || !Locale.JAPANESE.equals(original.locale)
                || !original.cues[0].text.equals("電話")) throw new AssertionError("Missing original track");
        if (PhoneSubtitlePack.load(archive, "tel-missing") != null) throw new AssertionError("Unexpected match");
        try {
            PhoneSubtitlePack.validate(new File(args[1]));
            throw new AssertionError("Mismatched subtitle timeline accepted");
        } catch (java.io.IOException expected) {
            // Unusable updates must be rejected during staging.
        }
    }
}
