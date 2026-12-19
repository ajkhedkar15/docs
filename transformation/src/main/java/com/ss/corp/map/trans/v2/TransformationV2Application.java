package com.ss.corp.map.trans.v2;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** Only for running V2 on its own. Do not copy this class into the real service: it has its own main class. */
@SpringBootApplication
public class TransformationV2Application {

    public static void main(String[] args) {
        SpringApplication.run(TransformationV2Application.class, args);
    }
}
