package com.example.ojcrawler;

import com.example.ojcrawler.service.CrawlerService;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class OjCrawlerApplication {

    public static void main(String[] args) {
        SpringApplication.run(OjCrawlerApplication.class, args);
    }

    @Bean
    public CommandLineRunner runCrawler(CrawlerService crawlerService) {
        return args -> crawlerService.run(args);
    }
} 