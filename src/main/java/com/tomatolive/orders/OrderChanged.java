package com.tomatolive.orders;

/** Published after the database transaction has committed. */
public record OrderChanged(String orderId) {}
