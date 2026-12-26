package cn.icla;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class IclaApplication {
    public static void main(String[] args) {
        SpringApplication.run(IclaApplication.class, args);
    }
}
