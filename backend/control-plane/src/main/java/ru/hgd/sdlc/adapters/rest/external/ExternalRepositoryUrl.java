package ru.hgd.sdlc.adapters.rest.external;

import java.net.URI;

final class ExternalRepositoryUrl {
    private ExternalRepositoryUrl() {}

    static String visible(String value) {
        if (value == null || value.length() > 2048) {
            return null;
        }
        if (value.matches("git@[a-zA-Z0-9][a-zA-Z0-9.-]*:[a-zA-Z0-9_][a-zA-Z0-9._/-]*")
                && !value.contains("/../") && !value.endsWith("/..")) {
            return value;
        }
        try {
            var uri = URI.create(value);
            String user = uri.getRawUserInfo();
            boolean https = "https".equalsIgnoreCase(uri.getScheme()) && user == null;
            boolean ssh = "ssh".equalsIgnoreCase(uri.getScheme()) && "git".equals(user);
            if ((!https && !ssh) || uri.getHost() == null || uri.getRawQuery() != null
                    || uri.getRawFragment() != null || uri.getPort() > 65535
                    || !uri.getRawPath().matches("/[a-zA-Z0-9_][a-zA-Z0-9._/-]*")
                    || !uri.normalize().equals(uri)) {
                return null;
            }
            return value;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }
}
