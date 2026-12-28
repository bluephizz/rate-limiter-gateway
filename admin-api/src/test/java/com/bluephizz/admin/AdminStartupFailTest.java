package com.bluephizz.admin;

import static org.assertj.core.api.Assertions.assertThat;

import com.bluephizz.admin.security.AdminAuthFilter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class AdminStartupFailTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(AdminAuthFilter.class);

    @Test
    void springContextFailsStartupWhenAdminApiKeyUnset() {
        runner.run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                    .hasRootCauseInstanceOf(IllegalStateException.class)
                    .hasRootCauseMessage("ADMIN_API_KEY (admin.api-key) must be set and non-blank");
        });
    }

    @Test
    void springContextFailsStartupWhenAdminApiKeyBlank() {
        runner.withPropertyValues("admin.api-key=   ")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class);
                });
    }
}
