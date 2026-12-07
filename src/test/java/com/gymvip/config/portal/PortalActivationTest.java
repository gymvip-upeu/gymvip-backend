package com.gymvip.config.portal;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.junit.jupiter.api.Assertions.*;
class PortalActivationTest {
    @Test void portalDoesNotActivateByDefaultOrRequireFilesForTheExistingApi() {
        new ApplicationContextRunner().withUserConfiguration(PortalWebConfig.class).run(context -> {
            assertNull(context.getStartupFailure());
            assertFalse(context.containsBean("portalBundle"));
            assertFalse(context.containsBean("publicPortalFilter"));
        });
    }
}
