package com.adiossoftware.dockerbrowsermanager.web;

import com.adiossoftware.dockerbrowsermanager.dto.ContainerResponse;
import com.adiossoftware.dockerbrowsermanager.service.ContainerMonitorService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class ContainersController {

    private final ContainerMonitorService monitor;

    public ContainersController(ContainerMonitorService monitor) {
        this.monitor = monitor;
    }

    @GetMapping("/containers")
    public ContainerResponse containers(@RequestParam(name = "refresh", defaultValue = "false") boolean refresh) {
        return monitor.getContainers(refresh);
    }

    @PostMapping("/containers/refresh")
    public ContainerResponse refresh() {
        return monitor.refresh();
    }

    @PostMapping("/containers/check")
    public ContainerResponse check() {
        return monitor.checkNow();
    }
}