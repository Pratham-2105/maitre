package io.github.pratham2105.maitre;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class MaitreApplication {

    public static void main(String[] args) {
        SpringApplication.run(MaitreApplication.class, args);
    }

}
