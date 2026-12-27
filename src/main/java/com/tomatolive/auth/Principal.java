package com.tomatolive.auth;

import com.tomatolive.common.ApiException;

public record Principal(String id, String role) {
    public boolean is(String r) { return role.equals(r); }
    public boolean isAdmin() { return is("admin"); }
    public void require(String... roles) {
        for (String r : roles) if (role.equals(r)) return;
        throw ApiException.forbidden();
    }
}
