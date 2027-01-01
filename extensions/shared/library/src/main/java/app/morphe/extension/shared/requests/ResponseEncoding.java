/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to Morphe contributions.
 */

package app.morphe.extension.shared.requests;

import java.net.HttpURLConnection;

public final class ResponseEncoding {

    private ResponseEncoding() {
    }

    public static void forceIdentityEncoding(HttpURLConnection connection) {
        connection.setRequestProperty("Accept-Encoding", "identity");
    }
}
