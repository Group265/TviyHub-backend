package team.project.TviyHub.workspace;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "floorplan_settings")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class FloorplanSettings {

    @Id
    private Long id;

    @Column(name = "config_json", columnDefinition = "TEXT", nullable = false)
    private String configJson;
}
