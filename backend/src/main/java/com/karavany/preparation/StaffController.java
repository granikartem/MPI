package com.karavany.preparation;

import com.karavany.organization.domain.Role;
import com.karavany.preparation.TripPreparation.StaffMember;
import com.karavany.security.SessionUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
public class StaffController {

    private final TripPreparationStore store;

    public StaffController(TripPreparationStore store) {
        this.store = store;
    }

    @GetMapping("/api/staff")
    @Transactional(readOnly = true)
    public List<StaffMember> staff(HttpServletRequest http) {
        var actor = SessionUser.require(http);
        actor.requireRole(Role.DISPATCHER);
        return store.staff(actor.resolveOrganization(null), null);
    }
}
