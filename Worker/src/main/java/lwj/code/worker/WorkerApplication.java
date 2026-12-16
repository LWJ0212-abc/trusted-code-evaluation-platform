package lwj.code.worker;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.time.Clock;

@SpringBootApplication
@EnableScheduling
public class WorkerApplication {

    @Bean
    Clock workerClock() {
        return Clock.systemUTC();
    }

    /** 启动 Worker Spring Boot 应用。 */
    public static void main(String[] args) {
        SpringApplication.run(WorkerApplication.class, args);
    }

}
