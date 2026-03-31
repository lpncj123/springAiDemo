package cn.lp.springaidemo.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/**")                    // 所有接口
            .allowedOriginPatterns("*")           // 开发阶段允许所有来源（生产环境建议改成具体域名）
            .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
            .allowedHeaders("*")
            .allowCredentials(false)              // SSE 通常不需要 credentials，设为 false
            .maxAge(3600);                        // 预检请求缓存时间
    }
}