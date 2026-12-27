package kg.flowercrm;

import jakarta.persistence.*;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;

@Entity
@Table(name = "staff")
class Staff {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) Long id;
    @Column(nullable = false, unique = true, length = 150) String username;
    @Column(name = "password_hash", nullable = false) String passwordHash;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 12) Role role;
    @Column(nullable = false) boolean enabled = true;
    @Version @Column(nullable=false) long version;

    enum Role { OWNER, MANAGER, EMPLOYEE }
}

interface StaffRepository extends JpaRepository<Staff,Long> {
    boolean existsByRoleAndEnabledTrue(Staff.Role role);
    Optional<Staff> findByUsername(String username);
}
