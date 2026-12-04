package com.amauta.amauta_backend;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.context.TestPropertySource;

@EnabledIfEnvironmentVariable(named="AMAUTA_ISOLATED_POSTGRES", matches="true")
@TestPropertySource(properties={
    "spring.datasource.url=jdbc:postgresql://127.0.0.1:55432/mini_inventory_qa",
    "spring.datasource.driver-class-name=org.postgresql.Driver",
    "spring.datasource.username=inventory_qa",
    "spring.datasource.password=isolated-unused-password",
    "spring.jpa.hibernate.ddl-auto=update"
})
class InventoryMovementsPostgresTest extends InventoryMovementsHttpTest { }
