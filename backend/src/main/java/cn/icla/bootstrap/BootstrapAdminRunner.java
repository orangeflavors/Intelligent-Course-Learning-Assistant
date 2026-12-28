package cn.icla.bootstrap;

import cn.icla.audit.AuditService;
import cn.icla.common.Db;
import cn.icla.common.Ids;
import cn.icla.common.Times;
import cn.icla.config.IclaProperties;
import cn.icla.security.PasswordService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * Ensures a fresh, non-demo database has a platform administrator.
 *
 * In local/demo mode (H2) the Flyway demo seed normally creates all accounts first, so this
 * runner is a no-op. In production (mysql profile, no demo seed) set ICLA_ADMIN_PASSWORD before
 * the first start. The password is hashed with Argon2id and is never logged.
 */
@Component
@Order(10)
public class BootstrapAdminRunner implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(BootstrapAdminRunner.class);
    private final Db db;
    private final PasswordService passwords;
    private final IclaProperties props;
    private final AuditService audit;

    public BootstrapAdminRunner(Db db, PasswordService passwords, IclaProperties props, AuditService audit) {
        this.db = db;
        this.passwords = passwords;
        this.props = props;
        this.audit = audit;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (db.count("SELECT COUNT(*) FROM app_user") > 0) return;
        String password = System.getenv("ICLA_ADMIN_PASSWORD");
        if (password == null || password.isBlank()) {
            if (props.demo.enabled) {
                password = props.demo.password;
            } else {
                throw new IllegalStateException(
                        "No accounts exist and ICLA_ADMIN_PASSWORD is not set. "
                                + "Set ICLA_ADMIN_PASSWORD to a strong 8–64 character password containing letters and digits "
                                + "before the first production start.");
            }
        }
        try {
            passwords.requirePolicy(password);
        } catch (RuntimeException ex) {
            throw new IllegalStateException("ICLA_ADMIN_PASSWORD does not satisfy the password policy (8–64 chars, letters and digits).", ex);
        }
        String id = Ids.newId();
        String now = Times.now();
        db.insert("INSERT INTO app_user (id,username,username_normalized,display_name,password_hash,platform_role,status,"
                        + "auth_version,must_change_password,created_at,updated_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                id, "admin", "admin", "平台管理员", passwords.hash(password), "ADMIN", "ACTIVE", 1, 0, now, now);
        audit.anonymous("USER_CREATED", id, "ADMIN", "SUCCESS", null,
                Map.of("username", "admin", "role", "ADMIN", "bootstrap", true));
        log.info("Initial platform administrator created (username: admin). " + (props.demo.enabled ? "Local demo mode." : "Password taken from ICLA_ADMIN_PASSWORD."));
    }
}
