package probe;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestTemplate;

@SpringBootApplication
public class Application {
    public static void main(String[] args) {
        try (ConfigurableApplicationContext app = SpringApplication.run(Application.class, args)) {
            String port = app.getEnvironment().getRequiredProperty("local.server.port");
            String result = new RestTemplate().getForObject("http://127.0.0.1:" + port + "/double?n=21", String.class);
            System.out.println("RESULT=" + result);
        }
    }
}

@RestController
class Controller {
    private final Calculator calculator;

    Controller(Calculator calculator) {
        this.calculator = calculator;
    }

    @GetMapping("/double")
    public String handle(@RequestParam("n") int value) {
        return calculator.twice(value);
    }
}

@Service
class Calculator {
    @Value("${probe.prefix}")
    private String prefix;

    public String twice(int value) {
        return prefix + "-" + (2 * value);
    }
}
