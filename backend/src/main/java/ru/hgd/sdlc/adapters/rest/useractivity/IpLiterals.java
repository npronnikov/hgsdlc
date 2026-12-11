package ru.hgd.sdlc.adapters.rest.useractivity;

/** Строка — IP-литерал (IPv4 или IPv6). Проверка синтаксическая, без обращений к DNS. */
final class IpLiterals {

    private IpLiterals() {
    }

    static boolean isIpLiteral(String value) {
        return value != null && (isIpv4(value) || isIpv6(value));
    }

    private static boolean isIpv4(String value) {
        String[] groups = value.split("\\.", -1);
        if (groups.length != 4) {
            return false;
        }
        for (String group : groups) {
            if (group.isEmpty() || group.length() > 3 || !isAsciiDigits(group) || Integer.parseInt(group) > 255) {
                return false;
            }
        }
        return true;
    }

    private static boolean isIpv6(String value) {
        if (value.isEmpty()) {
            return false;
        }
        int compression = value.indexOf("::");
        if (compression != value.lastIndexOf("::")) {
            return false;
        }
        String head = compression < 0 ? value : value.substring(0, compression);
        String tail = compression < 0 ? "" : value.substring(compression + 2);
        // Без "::" должно быть ровно восемь групп, с "::" меньше: сжатие заменяет хотя бы одну
        int headGroups = head.isEmpty() ? 0 : groups(head, compression < 0);
        int tailGroups = tail.isEmpty() ? 0 : groups(tail, true);
        if (headGroups < 0 || tailGroups < 0) {
            return false;
        }
        return compression < 0 ? headGroups == 8 : headGroups + tailGroups < 8;
    }

    /**
     * Число групп в секции; последняя группа может быть вложенным IPv4 и занимает две.
     *
     * @return -1, если секция некорректна
     */
    private static int groups(String section, boolean ipv4TailAllowed) {
        String[] parts = section.split(":", -1);
        int count = 0;
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            if (i == parts.length - 1 && ipv4TailAllowed && isIpv4(part)) {
                count += 2;
            } else if (!isHexGroup(part)) {
                return -1;
            } else {
                count++;
            }
        }
        return count;
    }

    private static boolean isHexGroup(String part) {
        if (part.isEmpty() || part.length() > 4) {
            return false;
        }
        for (int i = 0; i < part.length(); i++) {
            char symbol = part.charAt(i);
            boolean hex = (symbol >= '0' && symbol <= '9') || (symbol >= 'a' && symbol <= 'f')
                    || (symbol >= 'A' && symbol <= 'F');
            if (!hex) {
                return false;
            }
        }
        return true;
    }

    static boolean isAsciiDigits(String value) {
        if (value.isEmpty()) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char symbol = value.charAt(i);
            if (symbol < '0' || symbol > '9') {
                return false;
            }
        }
        return true;
    }
}
