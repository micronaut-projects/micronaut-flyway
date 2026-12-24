package example;


import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import javax.sql.DataSource;

import io.micronaut.context.ApplicationContext;
import io.micronaut.flyway.DefaultFlywayConfigurationCustomizer;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

@MicronautTest
class FlywayTest {

    @Test
    void testFlywayMigration(DataSource dataSource) throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            try (PreparedStatement preparedStatement = connection.prepareStatement("select * from users")) {
                try (ResultSet resultSet = preparedStatement.executeQuery()) {
                    Assertions.assertTrue(resultSet.next());
                }
            }
        }
    }

    @Test
    void testSubclassUsesSuppliedConfigurationName(ApplicationContext context) {
        String name = "books";
        DefaultFlywayConfigurationCustomizer customizer = new TestCustomizer(context, name);

        Assertions.assertEquals(name, customizer.getName());
    }

    private static final class TestCustomizer extends DefaultFlywayConfigurationCustomizer {
        private TestCustomizer(ApplicationContext context, String name) {
            super(context, name);
        }
    }
}
