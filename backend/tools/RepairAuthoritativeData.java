import com.sree.swingengine.SwingEngineApplication;
import com.sree.swingengine.market.integrity.AuthoritativeDataRepairService;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;

/** Explicit, idempotent repair from the versioned official-source manifest. */
class RepairAuthoritativeData {
    public static void main(String[] args) {
        try (var context = new SpringApplicationBuilder(SwingEngineApplication.class)
                .web(WebApplicationType.NONE)
                .properties("spring.jpa.show-sql=false",
                        "logging.level.org.hibernate.SQL=INFO", "logging.level.org.hibernate.orm.jdbc.bind=INFO")
                .run("--application.mode=NONE")) {
            System.out.println("AUTHORITATIVE_REPAIR " + context.getBean(AuthoritativeDataRepairService.class).apply());
        }
    }
}
