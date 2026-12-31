package lms;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.web.server.ResponseStatusException;

import static org.springframework.http.HttpStatus.BAD_REQUEST;

@EnableScheduling
@EnableTransactionManagement
@SpringBootApplication
public class Application {
    public static void main(String[] args) {
        SpringApplication.run(Application.class, args);
    }

    static String env(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) throw new IllegalStateException("Missing " + key);
        return value;
    }

    static void require(boolean condition) {
        if (!condition) throw new ResponseStatusException(BAD_REQUEST);
    }

    @Bean
    HikariDataSource source() {
        var source = new HikariDataSource();
        source.setJdbcUrl(env("LMS_DB_URL"));
        source.setUsername(env("LMS_DB_USER"));
        source.setPassword(env("LMS_DB_PASSWORD"));
        source.setMaximumPoolSize(20);
        source.setMinimumIdle(2);
        source.setConnectionTimeout(5000);
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(source);
        return source;
    }

    @Bean
    DataSourceTransactionManager transactionManager(HikariDataSource source) {
        return new DataSourceTransactionManager(source);
    }

    @Bean
    JdbcTemplate database(HikariDataSource source) {
        return new JdbcTemplate(source);
    }
}
