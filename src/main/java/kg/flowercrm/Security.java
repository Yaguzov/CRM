package kg.flowercrm;

import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.web.filter.OncePerRequestFilter;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;

@Configuration
class Security {
    private static class SessionUser extends User {
        final long version;
        SessionUser(Staff u) {
            super(u.username,u.passwordHash,u.enabled,true,true,true,AuthorityUtils.createAuthorityList("ROLE_"+u.role.name()));
            version=u.version;
        }
    }

    @Bean org.springframework.boot.web.servlet.ServletListenerRegistrationBean<org.springframework.web.util.HttpSessionMutexListener> sessionMutex() {
        return new org.springframework.boot.web.servlet.ServletListenerRegistrationBean<>(new org.springframework.web.util.HttpSessionMutexListener());
    }

    @Bean PasswordEncoder passwordEncoder() { return new BCryptPasswordEncoder(); }

    @Bean UserDetailsService users(StaffRepository staff) {
        return username -> staff.findByUsername(username.strip())
            .map(u -> new SessionUser(u))
            .orElseThrow(() -> new UsernameNotFoundException("Пользователь не найден"));
    }

    @Bean ApplicationRunner initializeOwner(StaffRepository staff, PasswordEncoder encoder, Environment env) {
        return args -> {
            String username = env.getProperty("CRM_OWNER_USER", "").strip();
            String password = env.getProperty("CRM_OWNER_PASSWORD", "");
            if (!staff.existsByRoleAndEnabledTrue(Staff.Role.OWNER) && (!username.isEmpty() || !password.isEmpty())) {
                var owner = staff.findByUsername(username).orElseGet(Staff::new);
                if (owner.id != null && (owner.role != Staff.Role.OWNER || owner.enabled))
                    throw new IllegalStateException("Выберите новый логин или имя импортированного владельца.");
                owner.enabled = true;
                owner.username = Inputs.required(username, 150, "Укажите имя владельца.");
                owner.passwordHash = encoder.encode(Inputs.password(password));
                owner.role = Staff.Role.OWNER;
                staff.save(owner);
            }
        };
    }

    @Bean SecurityFilterChain filterChain(HttpSecurity http, StaffRepository staff) throws Exception {
        http.authorizeHttpRequests(auth -> auth
            .requestMatchers("/", "/index.html", "/assets/**", "/favicon.svg", "/error", "/api/csrf").permitAll()
            .requestMatchers("/api/session/login").permitAll()
            .requestMatchers("/api/staff", "/api/staff/**", "/api/shop").hasRole("OWNER")
            .requestMatchers("/api/catalog-ai", "/api/catalog-ai/**").hasAnyRole("OWNER", "MANAGER")
            .requestMatchers(HttpMethod.GET, "/api/report").hasAnyRole("OWNER", "MANAGER")
            .requestMatchers(HttpMethod.POST, "/api/categories", "/api/products", "/api/suppliers", "/api/batches", "/api/batches/**", "/api/recipes").hasAnyRole("OWNER", "MANAGER")
            .requestMatchers(HttpMethod.PUT, "/api/categories/**", "/api/products/**", "/api/recipes/**").hasAnyRole("OWNER", "MANAGER")
            .requestMatchers("/api/**").authenticated()
            .anyRequest().denyAll())
            .formLogin(form -> form.loginProcessingUrl("/api/session/login")
                .successHandler((req,res,auth) -> res.setStatus(204))
                .failureHandler((req,res,ex) -> res.setStatus(401)))
            .logout(form -> form.logoutUrl("/api/session/logout").deleteCookies("JSESSIONID")
                .logoutSuccessHandler((req,res,auth) -> res.setStatus(204)))
            .exceptionHandling(config -> config.authenticationEntryPoint((req,res,ex) -> res.setStatus(401)));
        http.addFilterBefore(new OncePerRequestFilter() {
            @Override protected boolean shouldNotFilter(HttpServletRequest request) {
                return !request.getServletPath().startsWith("/api/");
            }
            @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain)
                throws ServletException, IOException {
                var auth=SecurityContextHolder.getContext().getAuthentication();
                if(auth!=null && auth.getPrincipal() instanceof SessionUser u &&
                   staff.findByUsername(u.getUsername()).filter(s->s.enabled && s.version==u.version).isEmpty()){
                    SecurityContextHolder.clearContext();
                    var session=request.getSession(false);
                    if(session!=null)session.invalidate();
                    response.setStatus(401);
                    return;
                }
                chain.doFilter(request,response);
            }
        },AuthorizationFilter.class);
        return http.build();
    }
}
