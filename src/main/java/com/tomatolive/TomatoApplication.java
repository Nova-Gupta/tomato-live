package com.tomatolive;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.net.URI;

@SpringBootApplication
@EnableScheduling
public class TomatoApplication {

    public static void main(String[] args) {
        // Hosting providers usually give postgres://user:pass@host:port/db, which JDBC cannot read.
        String url = System.getenv("DATABASE_URL");
        if (url != null && url.startsWith("postgres")) {
            URI u = URI.create(url);
            String query = u.getQuery() == null ? "" : "?" + u.getQuery();
            int port = u.getPort() == -1 ? 5432 : u.getPort();
            System.setProperty("spring.datasource.url", "jdbc:postgresql://" + u.getHost() + ":" + port + u.getPath() + query);
            String[] creds = u.getUserInfo().split(":", 2);
            System.setProperty("spring.datasource.username", creds[0]);
            System.setProperty("spring.datasource.password", creds.length > 1 ? creds[1] : "");
        }
        SpringApplication.run(TomatoApplication.class, args);
    }
}
