package com.gymvip.config.portal;

import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.security.SecurityProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name="gymvip.portal.enabled", havingValue="true")
public class PortalWebConfig {
    @Bean PortalBundle portalBundle(@Value("${gymvip.portal.root:/app/portal}") String directory) {
        return PortalBundle.load(Path.of(directory));
    }
    @Bean FilterRegistrationBean<PortalRoutingFilter> publicPortalFilter(PortalBundle bundle) {
        var registration = new FilterRegistrationBean<>(new PortalRoutingFilter(bundle));
        registration.setOrder(SecurityProperties.DEFAULT_FILTER_ORDER - 1);
        registration.setName("verifiedPublicPortal");
        return registration;
    }
}
