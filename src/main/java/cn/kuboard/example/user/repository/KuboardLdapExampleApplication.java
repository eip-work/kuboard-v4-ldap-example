package cn.kuboard.example.user.repository;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * 注意两点扫描范围（B2 拆分 service / config / web 包之后必须显式指定）：
 * <ul>
 *   <li>{@code scanBasePackages} 默认只扫启动类所在包（{@code cn.kuboard.example.user.repository}），
 *       会漏掉 {@code cn.kuboard.service} / {@code cn.kuboard.web} / {@code cn.kuboard.config}；</li>
 *   <li>{@code @ConfigurationPropertiesScan} 同理，不指定就是"启动类所在包"，{@code cn.kuboard.config} 扫不到。</li>
 * </ul>
 */
@SpringBootApplication(scanBasePackages = "cn.kuboard")
@ConfigurationPropertiesScan("cn.kuboard")
public class KuboardLdapExampleApplication {

	public static void main(String[] args) {
		SpringApplication.run(KuboardLdapExampleApplication.class, args);
	}

}