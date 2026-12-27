package com.tomatolive.auth;

import com.tomatolive.common.ApiException;
import com.tomatolive.common.Geo;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Service
public class UserService {
    private final JdbcTemplate db;
    private final BCryptPasswordEncoder passwords = new BCryptPasswordEncoder();
    private final String adminEmail;
    private final String adminPassword;

    public UserService(JdbcTemplate db, @Value("${app.admin-email}") String adminEmail,
                       @Value("${app.admin-password}") String adminPassword) {
        this.db = db;
        this.adminEmail = adminEmail;
        this.adminPassword = adminPassword;
    }

    public String create(String role, String email, String password, String name, Geo.Point at, int capacity) {
        String id = UUID.randomUUID().toString();
        try {
            db.update("INSERT INTO users(id, role, email, password_hash, name, lat, lng, capacity) VALUES (?,?,?,?,?,?,?,?)",
                    id, role, email == null ? null : email.toLowerCase(Locale.ROOT),
                    password == null ? null : passwords.encode(password), name,
                    at == null ? null : at.lat(), at == null ? null : at.lng(), capacity);
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("EMAIL_TAKEN", "This email is already registered");
        }
        return id;
    }

    public Principal login(String email, String password) {
        List<Map<String, Object>> rows = db.queryForList(
                "SELECT id, role, password_hash FROM users WHERE email = ?", email.toLowerCase(Locale.ROOT));
        if (rows.isEmpty() || !passwords.matches(password, (String) rows.get(0).get("password_hash"))) {
            throw new ApiException(org.springframework.http.HttpStatus.UNAUTHORIZED, "BAD_CREDENTIALS", "Wrong email or password");
        }
        return new Principal((String) rows.get(0).get("id"), (String) rows.get(0).get("role"));
    }

    @EventListener(ApplicationReadyEvent.class)
    void seedAdmin() {
        if (adminEmail.isBlank() || adminPassword.isBlank()) return;
        Integer n = db.queryForObject("SELECT count(*) FROM users WHERE email = ?", Integer.class, adminEmail.toLowerCase(Locale.ROOT));
        if (n != null && n == 0) create("admin", adminEmail, adminPassword, "Admin", null, 1);
    }
}
