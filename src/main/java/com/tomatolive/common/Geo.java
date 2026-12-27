package com.tomatolive.common;

public final class Geo {
    private Geo() {}

    public record Point(double lat, double lng) {}

    public static double km(Point a, Point b) {
        double dLat = Math.toRadians(b.lat() - a.lat());
        double dLng = Math.toRadians(b.lng() - a.lng());
        double h = Math.pow(Math.sin(dLat / 2), 2)
                + Math.cos(Math.toRadians(a.lat())) * Math.cos(Math.toRadians(b.lat())) * Math.pow(Math.sin(dLng / 2), 2);
        return 2 * 6371 * Math.asin(Math.sqrt(h));
    }

    /** Redis GEO only accepts latitudes within +/-85.05. */
    public static void validate(Double lat, Double lng) {
        if (lat == null || lng == null || !Double.isFinite(lat) || !Double.isFinite(lng)
                || Math.abs(lat) > 85.05 || Math.abs(lng) > 180) {
            throw ApiException.badRequest("lat and lng are required and must be valid coordinates");
        }
    }
}
