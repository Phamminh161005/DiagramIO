package com.diagramio;

import static com.tngtech.archunit.base.DescribedPredicate.describe;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.diagramio.api.CallerArgumentResolver;
import com.diagramio.infrastructure.security.BCryptPasswordHasher;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.bind.annotation.RestController;

/** Kiểm tra kiến trúc 3 tầng: API -> Nghiệp vụ (domain) -> Truy cập dữ liệu (infrastructure). */
class ArchitectureTest {

    private final JavaClasses classes = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.diagramio");

    @Test
    void domainKhongDungFramework() {
        noClasses().that().resideInAPackage("..domain..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "org.springframework..",
                        "jakarta.persistence..",
                        "jakarta.servlet..",
                        "org.hibernate..",
                        "java.sql..",
                        "javax.sql..",
                        "com.github.benmanes.caffeine..",
                        "io.lettuce..",
                        "io.micrometer..",
                        // B6: vẽ ảnh, PDF và LISTEN/NOTIFY là việc của tầng infrastructure
                        "java.awt..",
                        "javax.imageio..",
                        "org.apache.pdfbox..",
                        "org.postgresql..")
                // org.springframework.. đã gồm cả STOMP, WebSocket (org.springframework.messaging..,
                // org.springframework.web.socket.., B8): sự kiện cộng tác đi qua port DiagramEventPublisher
                .because("tầng nghiệp vụ chỉ được dùng Java thuần")
                .check(classes);
    }

    @Test
    void domainKhongPhuThuocTangKhac() {
        noClasses().that().resideInAPackage("..domain..")
                .should().dependOnClassesThat().resideInAnyPackage("..api..", "..infrastructure..", "..config..")
                .because("domain không được biết đến tầng API hay tầng dữ liệu")
                .check(classes);
    }

    @Test
    void apiKhongGoiThangTangDuLieu() {
        noClasses().that().resideInAPackage("..api..")
                .should().dependOnClassesThat().resideInAPackage("..infrastructure..")
                .because("API chỉ gọi service của domain, không gọi thẳng tầng dữ liệu")
                .check(classes);
    }

    @Test
    void infrastructureKhongGoiApi() {
        noClasses().that().resideInAPackage("..infrastructure..")
                .should().dependOnClassesThat().resideInAPackage("..api..")
                .check(classes);
    }

    @Test
    void chiCallerArgumentResolverTrongApiDocAuthentication() {
        noClasses().that().resideInAPackage("..api..")
                .and().doNotHaveFullyQualifiedName(CallerArgumentResolver.class.getName())
                .should().dependOnClassesThat().areAssignableTo(Authentication.class)
                .check(classes);
    }

    @Test
    void controllerKhongDungAuthenticationPrincipal() {
        noClasses().that().resideInAPackage("..api..")
                .and().areAnnotatedWith(RestController.class)
                .should().dependOnClassesThat().haveFullyQualifiedName(AuthenticationPrincipal.class.getName())
                .check(classes);
    }

    @Test
    void apiKhongPhuThuocRepositoryCuaDomain() {
        noClasses().that().resideInAPackage("..api..")
                .should().dependOnClassesThat(describe("là interface Repository của domain",
                        type -> type.isInterface()
                                && type.getName().startsWith("com.diagramio.domain.")
                                && type.getSimpleName().endsWith("Repository")))
                .check(classes);
    }

    /**
     * STOMP và WebSocket (B8) là một cổng vào như HTTP: cấu hình ở {@code config}, gửi sự kiện tới topic ở {@code api},
     * xác thực và phân quyền phiên ở {@code infrastructure.security} (như filter bảo mật). Tầng dữ liệu và domain không
     * biết đến chúng.
     */
    @Test
    void chiApiConfigVaInfrastructureSecurityDungStompWebSocket() {
        noClasses().that().resideOutsideOfPackages("com.diagramio.api..", "com.diagramio.config..",
                        "com.diagramio.infrastructure.security..")
                .should().dependOnClassesThat().resideInAnyPackage("org.springframework.messaging..",
                        "org.springframework.web.socket..")
                .check(classes);
    }

    @Test
    void bcryptPasswordHasherChiDuocDungBoiConfigVaInfrastructureSecurity() {
        noClasses().that().resideOutsideOfPackages("com.diagramio.config..", "com.diagramio.infrastructure.security..")
                .should().dependOnClassesThat().haveFullyQualifiedName(BCryptPasswordHasher.class.getName())
                .check(classes);
    }

    @Test
    void chiBcryptPasswordHasherDungBcryptPasswordEncoder() {
        noClasses().that().doNotHaveFullyQualifiedName(BCryptPasswordHasher.class.getName())
                .should().dependOnClassesThat().areAssignableTo(BCryptPasswordEncoder.class)
                .check(classes);
    }
}
