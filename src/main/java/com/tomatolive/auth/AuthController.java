package com.tomatolive.auth;

import com.tomatolive.common.Geo;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    public record Register(@NotBlank @Email String email,
                           @NotBlank @Size(min = 8, max = 72) String password,
                           @NotNull @Pattern(regexp = "customer|restaurant|rider", message = "must be customer, restaurant or rider") String role,
                           @Size(max = 100) String name, Double lat, Double lng,
                           @Min(1) @Max(10) Integer capacity) {}

    public record Login(@NotBlank String email, @NotBlank String password) {}

    private final UserService users;
    private final JwtService jwt;

    public AuthController(UserService users, JwtService jwt) {
        this.users = users;
        this.jwt = jwt;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> register(@Valid @RequestBody Register r) {
        Geo.Point at = null;
        if (r.role().equals("restaurant") || r.lat() != null || r.lng() != null) {
            Geo.validate(r.lat(), r.lng());
            at = new Geo.Point(r.lat(), r.lng());
        }
        String id = users.create(r.role(), r.email(), r.password(), r.name(), at, r.capacity() == null ? 2 : r.capacity());
        return Map.of("id", id, "role", r.role(), "token", jwt.issue(id, r.role()));
    }

    @PostMapping("/login")
    public Map<String, Object> login(@Valid @RequestBody Login l) {
        Principal p = users.login(l.email(), l.password());
        return Map.of("id", p.id(), "role", p.role(), "token", jwt.issue(p.id(), p.role()));
    }
}
