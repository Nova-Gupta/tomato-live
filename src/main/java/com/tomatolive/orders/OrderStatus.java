package com.tomatolive.orders;

import java.util.Set;

public enum OrderStatus {
    PLACED, ACCEPTED, READY, PICKED_UP, DELIVERED, CANCELLED;

    public boolean canMoveTo(OrderStatus next) {
        return switch (this) {
            case PLACED -> Set.of(ACCEPTED, CANCELLED).contains(next);
            case ACCEPTED -> Set.of(READY, CANCELLED).contains(next);
            case READY -> Set.of(PICKED_UP, CANCELLED).contains(next);
            case PICKED_UP -> Set.of(DELIVERED, CANCELLED).contains(next);
            case DELIVERED, CANCELLED -> false;
        };
    }

    /** Who may request a move from this status to the next one. */
    public boolean allowedFor(String role, OrderStatus next) {
        if (role.equals("admin")) return true;
        return switch (next) {
            case ACCEPTED, READY -> role.equals("restaurant");
            case PICKED_UP, DELIVERED -> role.equals("rider");
            case CANCELLED -> (role.equals("customer") && this == PLACED)
                    || (role.equals("restaurant") && this != PICKED_UP);
            case PLACED -> false;
        };
    }
}
