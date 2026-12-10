package lwj.code.worker;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class WorkerApplication {

    /** 启动 Worker Spring Boot 应用。 */
    public static void main(String[] args) {
        SpringApplication.run(WorkerApplication.class, args);
    }

}
