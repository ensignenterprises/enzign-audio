package com.ensignenterprises.audio.applemusic;

import com.apple.android.sdk.authentication.TokenProvider;
import java.util.function.Supplier;

/**
 * The tokens MusicKit plays with: the build's developer token and the signed-in user's
 * Music User Token. Written in Java so the methods newer SDK versions add to
 * TokenProvider are implemented without failing to compile against older ones.
 */
final class MusicKitTokens implements TokenProvider {
    private final String developerToken;
    private final Supplier<String> userToken;

    MusicKitTokens(String developerToken, Supplier<String> userToken) {
        this.developerToken = developerToken;
        this.userToken = userToken;
    }

    public String getDeveloperToken() {
        return developerToken;
    }

    public String getUserToken() {
        return userToken.get();
    }

    /** MusicKit looks the storefront up from the user's token when this is null. */
    public String getAppleMusicStoreFrontId() {
        return null;
    }

    @Override
    public String toString() {
        return "MusicKitTokens(…)";
    }
}
