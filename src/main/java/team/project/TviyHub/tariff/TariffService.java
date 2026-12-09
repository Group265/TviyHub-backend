package team.project.TviyHub.tariff;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import team.project.TviyHub.exception.ConflictException;
import team.project.TviyHub.exception.ResourceNotFoundException;
import team.project.TviyHub.tariff.dto.TariffRequest;
import team.project.TviyHub.workspace.Workspace;

import java.util.List;

@Service
@RequiredArgsConstructor
public class    TariffService {

    private final TariffRepository tariffRepository;
    private final TariffMapper tariffMapper;

    @Transactional(readOnly = true)
    public List<Tariff> getAllActiveTariffs() {
        return tariffRepository.findAll();
    }

    @Transactional(readOnly = true)
    public Tariff getTariffById(Long id) {
        return tariffRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Tariff with id: " + id + " not found"));
    }

    @Transactional
    public Tariff createTariff(TariffRequest request) {
        validateTariffCombination(request.workspaceType(), request.bookingType());

        tariffRepository.findByWorkspaceTypeAndBookingType(request.workspaceType(), request.bookingType())
                .ifPresent(t -> {
                    throw new ConflictException("Tariff for this workspace and booking type already exists");
                });
        Tariff tariff = tariffMapper.toEntity(request);
        return tariffRepository.save(tariff);
    }

    @Transactional
    public Tariff updateTariff(Long id, TariffRequest request) {
        validateTariffCombination(request.workspaceType(), request.bookingType());
        Tariff tariff = getTariffById(id);

        tariffRepository.findByWorkspaceTypeAndBookingType(request.workspaceType(), request.bookingType())
                .filter(t -> !t.getId().equals(id))
                .ifPresent(t -> {
                    throw new ConflictException("Another tariff for this workspace and booking type already exists");
                });

        tariffMapper.updateEntityFromDto(request, tariff);
        return tariffRepository.save(tariff);
    }

    private void validateTariffCombination(Workspace.WorkspaceType workspaceType, Tariff.BookingType bookingType) {
        if (workspaceType == Workspace.WorkspaceType.MEETING_ROOM && bookingType != Tariff.BookingType.HOURLY) {
            throw new team.project.TviyHub.exception.BadRequestException(
                    "A meeting room can only have an hourly tariff."
            );
        }
    }

    @Transactional
    public void deleteTariff(Long id) {
        Tariff tariff = getTariffById(id);
        tariffRepository.delete(tariff);
    }
}
