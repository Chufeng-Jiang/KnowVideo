package com.example.server;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;

@org.springframework.scheduling.annotation.EnableScheduling
@SpringBootApplication
@MapperScan("com.example.server.mapper")
public class ServerApplication {

  public static void main(String[] args) {
    // Use the Builder API to explicitly select a SERVLET web application
    // This prevents web server discovery failures
    new SpringApplicationBuilder(ServerApplication.class).web(WebApplicationType.SERVLET).run(args);
  }
}
