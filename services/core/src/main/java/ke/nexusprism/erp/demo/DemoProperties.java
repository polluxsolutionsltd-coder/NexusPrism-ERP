package ke.nexusprism.erp.demo;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Demo data for hosted previews. Off unless {@code NEXUSPRISM_DEMO_ENABLED=true}.
 *
 * @param enabled         create the demo organisation on start-up if it does not exist
 * @param adminPassword   password for admin@pollux.demo
 * @param viewerPassword  password for the read-only demo users
 */
@ConfigurationProperties("nexusprism.demo")
public record DemoProperties(boolean enabled, String adminPassword, String viewerPassword) {
}
