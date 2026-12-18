package com.example.llm.api;

import java.util.List;
import java.util.Map;

import com.example.llm.eval.EvalReport;
import com.example.llm.eval.EvalRunner;
import com.example.llm.routing.ModelCatalog;
import com.example.llm.routing.ModelRouter;
import com.example.llm.routing.TaskType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/evals")
public class EvalController {

    private final EvalRunner runner;
    private final ModelCatalog catalog;
    private final ModelRouter router;

    public EvalController(EvalRunner runner, ModelCatalog catalog, ModelRouter router) {
        this.runner = runner;
        this.catalog = catalog;
        this.router = router;
    }

    /** Ejecuta el golden dataset contra los modelos candidatos. {@code apply=true} aplica la recomendación al router. */
    @PostMapping("/run")
    public EvalReport run(@RequestParam(required = false) List<String> models,
                          @RequestParam(defaultValue = "true") boolean judge,
                          @RequestParam(defaultValue = "false") boolean apply) {
        EvalReport report = runner.run(models == null || models.isEmpty() ? catalog.aliases() : models,
                judge, EvalRunner.DEFAULT_THRESHOLDS);
        if (apply) runner.apply(report);
        return report;
    }

    @GetMapping("/routing")
    public Map<TaskType, String> routing() {
        return router.currentPolicy();
    }
}
