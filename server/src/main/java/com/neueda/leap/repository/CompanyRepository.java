package com.neueda.leap.repository;

import com.neueda.leap.model.Company;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CompanyRepository extends JpaRepository<Company, String> {
    List<Company> findAllByOrderBySymbol();

    List<Company> findByTypeIgnoreCase(String type);
}
