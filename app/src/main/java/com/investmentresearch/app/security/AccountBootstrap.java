package com.investmentresearch.app.security;

import com.investmentresearch.core.agent.AgentProperties;
import com.investmentresearch.core.auth.PasswordPolicy;
import com.investmentresearch.data.account.UserAccountStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 迁移只插入占位口令。第一次启动用环境变量换成哈希，并把单用户时期的文件挪到主人目录下。
 * 口令一旦写成哈希，后续启动不再读取 APP_OWNER_PASSWORD，避免重启把改过的口令覆盖掉。
 */
@Component
@Order(0)
public class AccountBootstrap implements ApplicationRunner {
    private static final Logger LOG = LoggerFactory.getLogger(AccountBootstrap.class);
    private static final Pattern RUN_FILE = Pattern.compile("[0-9A-Za-z_-]{8,64}\\.json");

    private final UserAccountStore accounts;
    private final PasswordHasher hasher;
    private final OwnerProperties properties;
    private final AgentProperties agentProperties;

    public AccountBootstrap(
            UserAccountStore accounts,
            PasswordHasher hasher,
            OwnerProperties properties,
            AgentProperties agentProperties) {
        this.accounts = accounts;
        this.hasher = hasher;
        this.properties = properties;
        this.agentProperties = agentProperties;
    }

    @Override
    public void run(ApplicationArguments args) {
        UserAccountStore.Row owner =
                accounts.findOwner().orElseThrow(() -> new IllegalStateException("缺少初始主人账号"));
        if ("PENDING".equals(owner.passwordHash())) {
            String username = properties.username();
            String usernameProblem = PasswordPolicy.usernameViolation(username);
            if (usernameProblem != null) {
                throw new IllegalStateException("初始主人用户名不合格：" + usernameProblem);
            }
            String passwordProblem = PasswordPolicy.violation(username, properties.password());
            if (passwordProblem != null) {
                throw new IllegalStateException(
                        "初始主人密码不合格：" + passwordProblem + "。请设置 APP_OWNER_PASSWORD");
            }
            accounts.activateOwner(owner.id(), username, hasher.hash(properties.password()));
            LOG.info("已启用初始主人 {}", username);
            owner = accounts.findOwner().orElseThrow();
        }
        moveLegacyFiles(agentProperties.dataDir(), owner.id());
    }

    /** 单用户时期的运行原文、Agent 会话和交易经验没有用户目录，归到主人名下。 */
    static void moveLegacyFiles(Path dataDir, long ownerId) {
        String user = Long.toString(ownerId);
        moveRunFiles(dataDir.resolve("runs"), user);
        moveDirectory(dataDir.resolve("sessions").resolve("default"), dataDir.resolve("sessions").resolve(user));
        moveExperience(dataDir.resolve("trading"), user);
    }

    private static void moveRunFiles(Path runs, String user) {
        if (!Files.isDirectory(runs)) {
            return;
        }
        Path target = runs.resolve(user);
        try (Stream<Path> files = Files.list(runs)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                String name = file.getFileName().toString();
                if (!RUN_FILE.matcher(name).matches()) {
                    continue;
                }
                Files.createDirectories(target);
                Path dest = target.resolve(name);
                if (!Files.exists(dest)) {
                    Files.move(file, dest, StandardCopyOption.ATOMIC_MOVE);
                }
            }
        } catch (IOException error) {
            LOG.warn("迁移运行原文失败：{}", error.toString());
        }
    }

    private static void moveDirectory(Path from, Path to) {
        if (!Files.isDirectory(from) || Files.exists(to)) {
            return;
        }
        try {
            Files.createDirectories(to.getParent());
            Files.move(from, to);
        } catch (IOException error) {
            LOG.warn("迁移会话目录失败：{}", error.toString());
        }
    }

    private static void moveExperience(Path trading, String user) {
        Path file = trading.resolve("experience.md");
        if (!Files.isRegularFile(file)) {
            return;
        }
        Path home = trading.resolve(user);
        Path dest = home.resolve("experience.md");
        if (Files.exists(dest)) {
            return;
        }
        try {
            Files.createDirectories(home);
            Files.move(file, dest);
            Path backup = trading.resolve("experience.md.bak");
            if (Files.isRegularFile(backup)) {
                Files.move(backup, home.resolve("experience.md.bak"));
            }
        } catch (IOException error) {
            LOG.warn("迁移交易经验失败：{}", error.toString());
        }
    }
}
