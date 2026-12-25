package ma.amcc;

import java.util.UUID;

public record User(UUID id, String email, String displayName, String role) {
    public boolean admin() {
        return "ADMIN".equals(role);
    }
}
