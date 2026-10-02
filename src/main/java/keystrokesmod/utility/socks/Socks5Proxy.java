package keystrokesmod.utility.socks;

import lombok.Getter;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

@Getter
public class Socks5Proxy {
    private final String host;
    private final int port;
    private final @Nullable String username;
    private final @Nullable String password;

    public Socks5Proxy(@NotNull String host, int port, @Nullable String username, @Nullable String password) {
        this.host = host;
        this.port = port;
        this.username = username;
        this.password = password;
    }

    public boolean hasAuthentication() {
        return this.username != null && !this.username.isEmpty();
    }

    @Override
    public String toString() {
        return this.host + ":" + this.port;
    }

    public static @Nullable Socks5Proxy parse(@Nullable String input) {
        if (input == null) {
            return null;
        }

        String value = input.trim();
        if (value.isEmpty()) {
            return null;
        }

        String username = null;
        String password = null;

        int at = value.lastIndexOf('@');
        if (at != -1) {
            String[] credentials = value.substring(0, at).split(":", 2);
            value = value.substring(at + 1);

            if (credentials.length == 2) {
                username = credentials[0];
                password = credentials[1];
            } else if (credentials.length == 1) {
                username = credentials[0];
            }
        }

        String[] parts = value.split(":");
        if (parts.length < 2 || parts.length > 4) {
            return null;
        }

        int port;
        try {
            port = Integer.parseInt(parts[1].trim());
        } catch (NumberFormatException e) {
            return null;
        }

        String host = parts[0].trim();
        if (host.isEmpty() || port < 1 || port > 65535) {
            return null;
        }

        if (parts.length >= 3 && !parts[2].isEmpty()) {
            username = parts[2];
        }

        if (parts.length == 4 && !parts[3].isEmpty()) {
            password = parts[3];
        }

        return new Socks5Proxy(host, port, username, password);
    }
}
