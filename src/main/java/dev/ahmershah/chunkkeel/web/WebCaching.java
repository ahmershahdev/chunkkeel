package dev.ahmershah.chunkkeel.web;

import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.filter.ShallowEtagHeaderFilter;

@Configuration
public class WebCaching {
    @Bean
    FilterRegistrationBean<ShallowEtagHeaderFilter> publicResourceEtags() {
        var etag = new ShallowEtagHeaderFilter();
        etag.setWriteWeakETag(true);
        var filter = new FilterRegistrationBean<>(etag);
        filter.addUrlPatterns("/assets/*", "/favicon.svg", "/robots.txt", "/sitemap.xml", "/llms.txt", "/llms-full.txt");
        return filter;
    }
}
