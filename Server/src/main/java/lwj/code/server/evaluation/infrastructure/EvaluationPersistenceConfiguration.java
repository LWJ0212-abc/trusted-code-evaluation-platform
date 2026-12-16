package lwj.code.server.evaluation.infrastructure;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Configuration;

/** 注册 Server 租约和执行尝试的 MyBatis Mapper。 */
@Configuration
@MapperScan("lwj.code.server.evaluation.infrastructure.mapper")
public class EvaluationPersistenceConfiguration {
}
