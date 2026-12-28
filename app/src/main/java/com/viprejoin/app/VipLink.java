package com.viprejoin.app;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Turns a VIP server link into one that opens straight in the Roblox app. */
final class VipLink {
    private static final Pattern PLACE = Pattern.compile("roblox\\.com/(?:[a-z-]+/)?games/(\\d+)");
    private static final Pattern CODE = Pattern.compile("[?&]privateServerLinkCode=([A-Za-z0-9_-]+)");
    private static final Pattern SHARE = Pattern.compile("roblox\\.com/share(?:-links)?/?\\?(?:[^#\\s]*&)?code=([A-Za-z0-9]+)");

    private VipLink() {}

    /** Returns null if it isn't a VIP link. */
    static String toDeepLink(String text) {
        if (text == null) return null;
        Matcher share = SHARE.matcher(text);
        if (share.find()) {
            if (text.contains("type=") && !text.contains("type=Server")) return null;
            return "roblox://navigation/share_links?code=" + share.group(1) + "&type=Server";
        }
        Matcher place = PLACE.matcher(text);
        Matcher code = CODE.matcher(text);
        if (place.find() && code.find()) {
            return "roblox://placeId=" + place.group(1) + "&linkCode=" + code.group(1);
        }
        return null;
    }
}
