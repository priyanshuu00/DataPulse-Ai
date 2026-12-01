package com.datapulse.ai.api;

import com.datapulse.ai.api.config.SecurityConfig;
import com.datapulse.ai.api.controller.AdminController;
import com.datapulse.ai.api.service.AdminService;
import com.datapulse.ai.core.ports.UserRepositoryPort;
import com.datapulse.ai.security.JwtService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Proves the /api/v1/admin/** route guard rejects non-company-admins through SecurityConfig. */
@WebMvcTest
@ContextConfiguration(classes = {AdminController.class, SecurityConfig.class})
class AdminSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private AdminService adminService;

    @MockBean
    private JwtService jwtService;

    @MockBean
    private UserRepositoryPort userRepository;

    @Test
    @DisplayName("INDIVIDUAL users receive 403 on admin endpoints")
    @WithMockUser(username = "individual", roles = "INDIVIDUAL")
    void individualIsForbidden() throws Exception {
        mockMvc.perform(get("/api/v1/admin/overview"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/admin/users"))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("COMPANY_EMPLOYEE users receive 403 on admin endpoints")
    @WithMockUser(username = "employee", roles = "COMPANY_EMPLOYEE")
    void employeeIsForbidden() throws Exception {
        mockMvc.perform(get("/api/v1/admin/overview"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/admin/datasets"))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("COMPANY_ADMIN users reach the admin controller")
    @WithMockUser(username = "admin", roles = "COMPANY_ADMIN")
    void companyAdminIsAllowed() throws Exception {
        when(adminService.getOverview()).thenReturn(null);

        mockMvc.perform(get("/api/v1/admin/overview"))
                .andExpect(status().isOk());
    }
}
