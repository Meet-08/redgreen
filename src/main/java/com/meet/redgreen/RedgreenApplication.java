package com.meet.redgreen;

import com.meet.redgreen.config.AppProperties;
import com.meet.redgreen.config.OpenObserveProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties({AppProperties.class, OpenObserveProperties.class})
public class RedgreenApplication {

    public static void main(String[] args) {
        SpringApplication.run(RedgreenApplication.class, args);
    }

}
