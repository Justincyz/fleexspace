import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;

/**
 * dev 脚本专用小工具（联调轮）：zonky 的 PG 二进制包不含 psql，dev-db.sh 用本工具
 * 完成建库与巡检查询。单文件源码程序，用法（由 dev-db.sh 封装，勿直接记命令）：
 *   java -cp <pgjdbc:junixsocket jars> scripts/DbTool.java createdb
 *   java -cp <pgjdbc:junixsocket jars> scripts/DbTool.java sql "select ..."
 * 连接参数走环境变量：DEV_PG_PORT（默认 15457）、DEV_PG_SOCKET（默认 /tmp/.s.PGSQL.<port>）、
 * DEV_PG_DB（sql 子命令目标库，默认 fleex_dev）。
 */
public class DbTool {

    private static String url(String db) {
        String port = System.getenv().getOrDefault("DEV_PG_PORT", "15457");
        String socket = System.getenv().getOrDefault("DEV_PG_SOCKET", "/tmp/.s.PGSQL." + port);
        return "jdbc:postgresql://localhost:" + port + "/" + db
                + "?sslmode=disable&socketFactory=org.newsclub.net.unix.AFUNIXSocketFactory$FactoryArg"
                + "&socketFactoryArg=" + socket;
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            System.err.println("usage: DbTool createdb | sql \"<query>\"");
            System.exit(2);
        }
        switch (args[0]) {
            case "createdb" -> {
                String db = System.getenv().getOrDefault("DEV_PG_DB", "fleex_dev");
                try (Connection c = DriverManager.getConnection(url("postgres"), "postgres", System.getenv().getOrDefault("DEV_PG_PASSWORD", ""));
                     Statement st = c.createStatement()) {
                    ResultSet rs = st.executeQuery("SELECT 1 FROM pg_database WHERE datname='" + db + "'");
                    if (!rs.next()) {
                        st.execute("CREATE DATABASE " + db);
                        System.out.println("CREATED " + db);
                    } else {
                        System.out.println("EXISTS " + db);
                    }
                }
            }
            case "sql" -> {
                String db = System.getenv().getOrDefault("DEV_PG_DB", "fleex_dev");
                try (Connection c = DriverManager.getConnection(url(db), "postgres", System.getenv().getOrDefault("DEV_PG_PASSWORD", ""));
                     Statement st = c.createStatement();
                     ResultSet rs = st.executeQuery(args[1])) {
                    ResultSetMetaData md = rs.getMetaData();
                    while (rs.next()) {
                        StringBuilder sb = new StringBuilder();
                        for (int i = 1; i <= md.getColumnCount(); i++) {
                            if (i > 1) {
                                sb.append(" | ");
                            }
                            sb.append(rs.getString(i));
                        }
                        System.out.println(sb);
                    }
                }
            }
            default -> {
                System.err.println("unknown subcommand: " + args[0]);
                System.exit(2);
            }
        }
    }
}
