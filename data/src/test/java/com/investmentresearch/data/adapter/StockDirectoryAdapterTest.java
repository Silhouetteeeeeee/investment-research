package com.investmentresearch.data.adapter;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.baomidou.mybatisplus.core.config.GlobalConfig;
import com.baomidou.mybatisplus.core.toolkit.GlobalConfigUtils;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.common.Json;
import com.github.tomakehurst.wiremock.stubbing.StubMapping;
import com.investmentresearch.core.domain.StockRef;
import com.investmentresearch.core.domain.ToolResult;
import com.investmentresearch.core.tool.ResolveCompanyTool;
import com.investmentresearch.data.persistence.StockEntity;
import com.investmentresearch.data.persistence.StockMapper;
import com.investmentresearch.data.sync.StockMasterSync;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.investmentresearch.data.upstream.RestClientUpstreamClient;
import com.investmentresearch.data.upstream.UpstreamClient;
import org.slf4j.LoggerFactory;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

class StockDirectoryAdapterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String CLIST_PATH = "/api/qt/clist/get";
    private static final Path REPO_ROOT = findRepoRoot();
    private static final long EXPECTED_STOCKS = 5_563;

    @TempDir Path tempDir;

    private WireMockServer server;
    private SqlSession session;
    private UnpooledDataSource dataSource;
    private StockMapper mapper;
    private StockMasterSync sync;
    private StockDirectoryAdapter adapter;
    private ResolveCompanyTool tool;

    @BeforeEach
    void setUp() throws Exception {
        server = new WireMockServer(options().dynamicPort());
        server.start();
        Path wiremock = REPO_ROOT.resolve("data/src/test/resources/wiremock/eastmoney");
        List<Path> pages;
        try (Stream<Path> files = Files.list(wiremock)) {
            pages =
                    files.filter(
                                    file ->
                                            file.getFileName()
                                                    .toString()
                                                    .matches("stock-list-p\\d+\\.json"))
                            .toList();
        }
        assertThat(pages).hasSize(56);
        for (Path page : pages) {
            server.addStubMapping(
                    Json.read(
                            Files.readString(page, StandardCharsets.UTF_8), StubMapping.class));
        }

        String url =
                "jdbc:sqlite:"
                        + tempDir.resolve("app.db").toAbsolutePath().toString().replace('\\', '/');
        Flyway.configure()
                .dataSource(url, null, null)
                .locations("classpath:db/migration/sqlite")
                .load()
                .migrate();

        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        GlobalConfig globalConfig = new GlobalConfig();
        globalConfig.setDbConfig(new GlobalConfig.DbConfig().setIdType(IdType.AUTO));
        GlobalConfigUtils.setGlobalConfig(configuration, globalConfig);
        dataSource = new UnpooledDataSource("org.sqlite.JDBC", url, null, null);
        configuration.setEnvironment(
                new Environment("test", new JdbcTransactionFactory(), dataSource));
        configuration.addMapper(StockMapper.class);
        SqlSessionFactory factory = new MybatisSqlSessionFactoryBuilder().build(configuration);
        // 手动 session 不参与 Spring 事务；关掉自动提交，让 5563 条写入留在同一事务里，
        // 否则每条 insert 各自 fsync，整页夹具回放要跑两分钟
        session = factory.openSession(false);
        mapper = session.getMapper(StockMapper.class);

        UpstreamClient client = RestClientUpstreamClient.allowingLoopback();
        sync =
                new StockMasterSync(
                        mapper,
                        client,
                        server.baseUrl() + CLIST_PATH,
                        new DataSourceTransactionManager(dataSource));
        adapter = new StockDirectoryAdapter(mapper, sync);
        tool = new ResolveCompanyTool(adapter);
    }

    @AfterEach
    void tearDown() {
        session.close();
        server.stop();
    }

    @Test
    void resolves_six_digit_code_and_sh_prefix_and_suffix_form() {
        for (String value : List.of("605499", "SH605499", "sh605499", "605499.SH")) {
            ToolResult result = tool.execute(Map.of("name_or_code", value), null);

            assertThat(result.ok()).as(value).isTrue();
            assertThat(result.company()).as(value).isEqualTo("605499");
            assertThat(result.data())
                    .as(value)
                    .containsEntry("code", "605499")
                    .containsEntry("name", "东鹏饮料");
        }
    }

    @Test
    void resolves_exact_name() {
        ToolResult result = tool.execute(Map.of("name_or_code", "东鹏饮料"), null);

        assertThat(result.ok()).isTrue();
        assertThat(result.company()).isEqualTo("605499");
        assertThat(result.data()).containsEntry("name", "东鹏饮料");
    }

    @Test
    void unknown_name_returns_ok_false_with_no_candidates() {
        ToolResult result = tool.execute(Map.of("name_or_code", "不存在的公司"), null);

        assertThat(result.ok()).isFalse();
        assertThat(result.error()).isEqualTo("没有找到「不存在的公司」");
        assertThat(result.data()).isNull();
    }

    @Test
    void integer_name_or_code_and_non_string_types_follow_python() {
        ToolResult integer = tool.execute(Map.of("name_or_code", 605499), null);

        assertThat(integer.ok()).isTrue();
        assertThat(integer.company()).isEqualTo("605499");

        ToolResult bool = tool.execute(Map.of("name_or_code", true), null);

        assertThat(bool.ok()).isFalse();
        assertThat(bool.error()).isEqualTo("company 参数必须是字符串（收到 bool）");
    }

    @Test
    void master_table_is_loaded_once_when_empty() {
        // 一页 100 条、共 56 页；这里证明首次查询把整表写入，第二次查询不再抓
        assertThat(adapter.all()).hasSize((int) EXPECTED_STOCKS);
        assertThat(mapper.selectCount(null)).isEqualTo(EXPECTED_STOCKS);

        assertThat(adapter.byName("东鹏饮料")).contains(new StockRef("605499", "东鹏饮料"));
        assertThat(adapter.all()).hasSize((int) EXPECTED_STOCKS);

        server.verify(
                1,
                getRequestedFor(urlPathEqualTo(CLIST_PATH)).withQueryParam("pn", equalTo("1")));
    }

    @Test
    void stock_list_is_cached_until_the_table_revision_changes() {
        List<StockRef> first = adapter.all();
        assertThat(adapter.all()).isSameAs(first);
        assertThat(adapter.byCode("SH605499")).contains(new StockRef("605499", "东鹏饮料"));
        assertThat(adapter.byName("东鹏饮料")).contains(new StockRef("605499", "东鹏饮料"));

        mapper.update(
                null, Wrappers.<StockEntity>update().set("refreshed_at", "2099-01-01 00:00:00"));

        List<StockRef> reloaded = adapter.all();
        assertThat(reloaded).isNotSameAs(first).hasSize(first.size());
        assertThat(adapter.byCode("605499")).contains(new StockRef("605499", "东鹏饮料"));
    }

    @Test
    void upstream_failure_is_logged_before_cooldown() {
        Logger logger = (Logger) LoggerFactory.getLogger(StockDirectoryAdapter.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            server.resetAll();
            server.stubFor(
                    get(urlPathEqualTo(CLIST_PATH)).willReturn(aResponse().withStatus(500)));

            adapter.byCode("605499");

            assertThat(appender.list)
                    .anyMatch(
                            event ->
                                    event.getLevel() == Level.WARN
                                            && event.getFormattedMessage().contains("股票主表刷新失败"));
            assertThat(mapper.selectCount(null)).isZero();
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void scheduled_refresh_runs_only_for_the_leader() {
        assertThat(StockMasterSync.DEFAULT_ENDPOINT)
                .isEqualTo("https://push2.eastmoney.com/api/qt/clist/get");
        sync.scheduledRefresh();
        assertThat(mapper.selectCount(null)).isEqualTo(EXPECTED_STOCKS);
        server.resetRequests();

        StockMasterSync follower =
                new StockMasterSync(
                        mapper,
                        new RestClientUpstreamClient(),
                        server.baseUrl() + CLIST_PATH,
                        new DataSourceTransactionManager(dataSource),
                        () -> false);
        follower.scheduledRefresh();

        server.verify(0, getRequestedFor(urlPathEqualTo(CLIST_PATH)));
    }

    @Test
    void refresh_is_idempotent() {
        sync.refresh();
        long first = mapper.selectCount(null);
        sync.refresh();

        assertThat(first).isEqualTo(EXPECTED_STOCKS);
        assertThat(mapper.selectCount(null)).isEqualTo(first);
    }

    @Test
    void malformed_upstream_body_leaves_table_empty_and_returns_not_found() {
        server.resetAll();
        server.stubFor(
                get(urlPathEqualTo(CLIST_PATH))
                        .willReturn(
                                aResponse()
                                        .withStatus(200)
                                        .withHeader("Content-Type", "text/html")
                                        .withBody("<html>WAF</html>")));

        ToolResult result = tool.execute(Map.of("name_or_code", "不存在的公司"), null);

        assertThat(result.ok()).isFalse();
        assertThat(result.error()).isEqualTo("没有找到「不存在的公司」");
        assertThat(mapper.selectCount(null)).isZero();
    }

    @Test
    void empty_200_body_is_a_failure_not_an_empty_page() {
        assertInvalidEnvelopeFailsAndCoolsDown("");
    }

    @Test
    void json_without_data_envelope_is_a_failure_not_an_empty_page() {
        assertInvalidEnvelopeFailsAndCoolsDown("{\"rc\": 102}");
    }

    private void assertInvalidEnvelopeFailsAndCoolsDown(String body) {
        server.resetAll();
        server.stubFor(
                get(urlPathEqualTo(CLIST_PATH))
                        .willReturn(
                                aResponse()
                                        .withStatus(200)
                                        .withHeader("Content-Type", "application/json")
                                        .withBody(body)));

        ToolResult first = tool.execute(Map.of("name_or_code", "不存在的公司"), null);
        ToolResult second = tool.execute(Map.of("name_or_code", "不存在的公司"), null);

        assertThat(first.ok()).isFalse();
        assertThat(first.error()).isEqualTo("没有找到「不存在的公司」");
        assertThat(second.ok()).isFalse();
        assertThat(mapper.selectCount(null)).isZero();
        // 200 不重试；第二次查询已在 60s 冷却内，全程只打一次上游
        server.verify(1, getRequestedFor(urlPathEqualTo(CLIST_PATH)));
    }

    @Test
    void failed_load_is_not_retried_during_cooldown() {
        server.resetAll();
        server.stubFor(
                get(urlPathEqualTo(CLIST_PATH)).willReturn(aResponse().withStatus(500)));

        adapter.byName("东鹏饮料");
        adapter.byName("贵州茅台");

        // 客户端对 500 重试一次，共 2 次；第二次查询在 60s 冷却内，不再请求
        server.verify(2, getRequestedFor(urlPathEqualTo(CLIST_PATH)));
        assertThat(mapper.selectCount(null)).isZero();
    }

    @Test
    void three_resolve_company_goldens_match_field_by_field() throws Exception {
        seedFromSnapshot();

        Path goldenDirectory = REPO_ROOT.resolve("core/src/test/resources/golden/tools");
        Map<String, String> messages =
                MAPPER.readValue(
                        Files.readString(
                                REPO_ROOT.resolve(
                                        "core/src/test/resources/golden/tool-messages.json"),
                                StandardCharsets.UTF_8),
                        new TypeReference<Map<String, String>>() {});

        List<Path> goldens;
        try (Stream<Path> files = Files.list(goldenDirectory)) {
            goldens =
                    files.filter(
                                    file ->
                                            file.getFileName()
                                                    .toString()
                                                    .startsWith("resolve_company__"))
                            .sorted()
                            .toList();
        }
        assertThat(goldens).hasSize(3);

        for (Path file : goldens) {
            JsonNode golden = MAPPER.readTree(Files.readString(file, StandardCharsets.UTF_8));
            String query = golden.path("arguments").path("name_or_code").asText();
            ToolResult actual = tool.execute(Map.of("name_or_code", query), null);
            JsonNode expected = golden.path("result");
            String label = file.toString();

            assertThat(actual.ok()).as(label).isEqualTo(expected.path("ok").asBoolean());
            assertThat(actual.company()).as(label).isEqualTo(text(expected.get("company")));
            assertThat(actual.asOf()).as(label).isEqualTo(text(expected.get("as_of")));
            assertThat(actual.sources()).as(label).isEmpty();
            assertThat(actual.data())
                    .as(label)
                    .isEqualTo(MAPPER.convertValue(expected.get("data"), Object.class));
            assertThat(actual.error()).as(label).isEqualTo(text(expected.get("error")));
            assertThat(actual.cached()).as(label).isEqualTo(expected.path("cached").asBoolean());
            // 与 Python to_message() 的整串比对：除 fetched_at 外没有字段被忽略，这里 sources 为空
            assertThat(actual.toMessageJson())
                    .as(label)
                    .isEqualTo(messages.get(file.getFileName().toString()));
        }
    }

    private void seedFromSnapshot() throws Exception {
        Path snapshot = REPO_ROOT.resolve("core/src/test/resources/fixtures/stock-snapshot.db");
        String url = "jdbc:sqlite:" + snapshot.toString().replace('\\', '/');
        try (Connection connection = DriverManager.getConnection(url);
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("SELECT code, name FROM stock")) {
            while (rows.next()) {
                StockEntity row = new StockEntity();
                row.setCode(rows.getString("code"));
                row.setName(rows.getString("name"));
                row.setRefreshedAt("2026-10-30 00:00:00");
                mapper.insert(row);
            }
        }
    }

    private static String text(JsonNode node) {
        return node == null || node.isNull() ? null : node.asText();
    }

    private static Path findRepoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null) {
            Path pom = dir.resolve("pom.xml");
            try {
                if (Files.isRegularFile(pom)
                        && Files.readString(pom, StandardCharsets.UTF_8)
                                .contains("<module>data</module>")) {
                    return dir;
                }
            } catch (IOException ignored) {
                // keep walking up
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("Cannot locate repository root");
    }
}
