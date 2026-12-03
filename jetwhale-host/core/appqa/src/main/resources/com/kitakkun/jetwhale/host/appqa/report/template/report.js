"use strict";

// Renders the app QA report from window.JETWHALE_APP_QA_REPORT (data.js). Every value from the run,
// the app, a plugin or an agent becomes a text node: nothing here is parsed as HTML.
(function () {
  var report = window.JETWHALE_APP_QA_REPORT;
  var root = document.getElementById("report");
  if (!report) {
    root.textContent = "data.js is missing or could not be read.";
    return;
  }
  var record = report.record;
  var evaluations = {};
  ((report.evaluation && report.evaluation.items) || []).forEach(function (entry) { evaluations[entry.id] = entry; });
  var disputes = {};
  ((report.disputes && report.disputes.items) || []).forEach(function (entry) { disputes[entry.id] = entry; });
  var observationEvaluations = {};
  ((report.evaluation && report.evaluation.observations) || []).forEach(function (entry) { observationEvaluations[entry.id] = entry; });

  function el(tag, attributes) {
    var node = document.createElement(tag);
    Object.keys(attributes || {}).forEach(function (name) {
      var value = attributes[name];
      if (value === null || value === undefined || value === false) return;
      if (name === "className") node.className = value;
      else node.setAttribute(name, value === true ? "" : String(value));
    });
    for (var i = 2; i < arguments.length; i++) append(node, arguments[i]);
    return node;
  }

  function append(parent, child) {
    if (child === null || child === undefined || child === false) return;
    if (Array.isArray(child)) { child.forEach(function (c) { append(parent, c); }); return; }
    parent.appendChild(typeof child === "object" ? child : document.createTextNode(String(child)));
  }

  function qualifiedId(item) { return item.scenarioId + "/" + item.id; }
  function itemAnchor(item) { return "item-" + qualifiedId(item); }
  function stepAnchor(item, attempt, step) { return "step-" + qualifiedId(item) + "-a" + attempt.attempt + "-s" + step.index; }

  function chip(text, kind) { return el("span", { className: "chip " + (kind || "neutral") }, text); }

  function duration(fromMillis, toMillis) {
    if (toMillis === null || toMillis === undefined) return "";
    var millis = Math.max(0, toMillis - fromMillis);
    if (millis < 1000) return millis + " ms";
    var seconds = Math.round(millis / 100) / 10;
    if (seconds < 60) return seconds + " s";
    return Math.floor(seconds / 60) + " min " + Math.round(seconds % 60) + " s";
  }

  function time(epochMillis) { return epochMillis ? new Date(epochMillis).toLocaleString() : ""; }

  var OUTCOMES = ["failed", "flaky", "stopped", "blocked", "skipped", "running", "pending", "passed"];

  function section(title, id) {
    var heading = el("h2", { id: id }, title);
    var container = el("section", {}, heading);
    root.appendChild(container);
    return container;
  }

  function facts(pairs) {
    var list = el("dl", { className: "facts" });
    pairs.forEach(function (pair) {
      if (pair[1] === null || pair[1] === undefined || pair[1] === "" || (Array.isArray(pair[1]) && pair[1].length === 0)) return;
      list.appendChild(el("dt", {}, pair[0]));
      list.appendChild(el("dd", {}, Array.isArray(pair[1]) ? pair[1].join(", ") : pair[1]));
    });
    return list;
  }


  var lightbox = document.getElementById("lightbox");
  var lightboxImage = lightbox.querySelector("img");
  var lightboxCaption = lightbox.querySelector(".lightbox-caption");
  var lightboxClose = lightbox.querySelector(".lightbox-close");
  var focusBeforeLightbox = null;
  function openLightbox(file, caption) {
    lightboxImage.src = file;
    lightboxImage.alt = caption;
    lightboxCaption.textContent = caption;
    focusBeforeLightbox = document.activeElement;
    lightbox.hidden = false;
    lightboxClose.focus();
  }
  function closeLightbox() {
    if (lightbox.hidden) return;
    lightbox.hidden = true;
    lightboxImage.removeAttribute("src");
    if (focusBeforeLightbox) focusBeforeLightbox.focus();
  }
  lightbox.addEventListener("click", closeLightbox);
  document.addEventListener("keydown", function (event) { if (event.key === "Escape") closeLightbox(); });

  function zoomButton(image, file, caption) {
    var button = el("button", { type: "button", className: "zoom", "aria-label": "Show full size: " + caption }, image);
    button.addEventListener("click", function () { openLightbox(file, caption); });
    return button;
  }

  function mediaOf(evidence) { return evidence.path ? { file: evidence.path, thumbnail: report.thumbnails[evidence.path] || null } : null; }

  function imageFigure(evidence, caption) {
    var media = mediaOf(evidence);
    if (!media) return el("p", { className: "muted small" }, "Missing file: " + (evidence.path || evidence.title));
    var image = el("img", { src: media.thumbnail || media.file, alt: caption, loading: "lazy" });
    return el("figure", {}, zoomButton(image, media.file, caption), el("figcaption", {}, caption));
  }

  function isImage(evidence) { return evidence.mediaType && evidence.mediaType.indexOf("image/") === 0; }
  function isVideo(evidence) { return evidence.mediaType && evidence.mediaType.indexOf("video/") === 0; }

  function evidenceView(evidence) {
    var caption = evidence.title + (evidence.description ? " — " + evidence.description : "");
    if (isImage(evidence)) return imageFigure(evidence, caption);
    var media = mediaOf(evidence);
    if (isVideo(evidence)) {
      return media ? el("figure", {}, el("video", { src: media.file, controls: true, preload: "metadata" }), el("figcaption", {}, caption)) : null;
    }
    var body = evidence.json !== null && evidence.json !== undefined ? JSON.stringify(evidence.json, null, 2) : prettyText(evidence);
    var link = media ? el("a", { href: media.file }, "file") : null;
    if (body !== null) return el("details", { className: "provider" }, el("summary", {}, caption, link ? " · " : null, link), el("pre", {}, body));
    return link ? el("p", {}, el("a", { href: media.file }, caption)) : null;
  }

  function prettyText(evidence) {
    if (evidence.text === null || evidence.text === undefined) return null;
    if (evidence.mediaType !== "application/json") return evidence.text;
    try { return JSON.stringify(JSON.parse(evidence.text), null, 2); } catch (e) { return evidence.text; }
  }

  function videoClip(actor, fromMillis, toMillis) {
    var video = record.videos.filter(function (v) { return v.actor === actor && v.startedAtEpochMillis <= fromMillis; }).pop();
    if (!video) return null;
    var start = Math.max(0, (fromMillis - video.startedAtEpochMillis) / 1000 - 0.5);
    var end = Math.max(start + 1, ((toMillis || fromMillis) - video.startedAtEpochMillis) / 1000 + 0.5);
    var source = video.path + "#t=" + start.toFixed(1) + "," + end.toFixed(1);
    return el("figure", {}, el("video", { src: source, controls: true, preload: "metadata" }), el("figcaption", {}, actor + ": " + start.toFixed(1) + "–" + end.toFixed(1) + " s of the recording"));
  }

  function evidenceByActor(evidence) {
    var actors = Object.create(null);
    evidence.forEach(function (entry) { (actors[entry.actor] = actors[entry.actor] || []).push(entry); });
    return actors;
  }

  function evidenceGroups(entries) {
    var providers = Object.create(null);
    entries.forEach(function (entry) { (providers[entry.providerId] = providers[entry.providerId] || []).push(entry); });
    return Object.keys(providers).map(function (providerId) {
      var group = providers[providerId];
      var visual = group.filter(function (e) { return isImage(e) || isVideo(e); });
      var other = group.filter(function (e) { return !isImage(e) && !isVideo(e); });
      return el("div", { className: "provider" },
        el("div", { className: "small muted" }, providerId + (group[0].providerVersion ? " " + group[0].providerVersion : "")),
        visual.length ? el("div", { className: "media" }, visual.map(evidenceView)) : null,
        other.map(evidenceView));
    });
  }


  function countsOf(items) {
    var counts = {};
    items.forEach(function (item) { counts[item.outcome] = (counts[item.outcome] || 0) + 1; });
    return OUTCOMES.filter(function (o) { return counts[o]; }).map(function (o) { return chip(counts[o] + " " + o, o); });
  }

  function renderSummary() {
    var verdictKind = report.verdict.indexOf("verified") === 0 ? "verified" : report.verdict;
    var actors = Object.keys(record.environment.actors || {}).map(function (actor) {
      var env = record.environment.actors[actor];
      var described = Object.keys(env).filter(function (k) { return k !== "plugins" && k !== "sessionId"; }).map(function (k) { return k + " " + (typeof env[k] === "string" ? env[k] : JSON.stringify(env[k])); });
      return actor + ": " + described.join(", ");
    });
    var summary = el("section", { className: "summary" },
      el("h1", {}, "App QA report"),
      el("p", {}, el("span", { className: "verdict " + verdictKind }, report.verdict), " ", el("span", { className: "muted" }, "Run " + record.runId + " · " + record.phase)),
      el("div", { className: "counts" }, countsOf(record.items)),
      report.judgment && report.judgment.summary ? el("p", {}, report.judgment.summary) : null,
      facts([
        ["Started", time(record.startedAtEpochMillis)],
        ["Duration", record.finishedAtEpochMillis ? duration(record.startedAtEpochMillis, record.finishedAtEpochMillis) : "still running"],
        ["Scenarios", record.scenarios.map(function (s) { return s.title + " (" + s.path + ")"; })],
        ["Host", record.environment.hostVersion],
        ["Actors", actors],
        ["Capabilities", record.environment.capabilities],
        ["Network", record.environment.guard],
        ["Turned off", record.features.disabled],
        ["Budgets hit", record.features.budgetsHit],
        ["Aborted", record.aborted],
        ["Host changes", record.hostChanges],
      ]));
    root.appendChild(summary);
  }

  function renderPreflight() {
    if (!record.preflight.length) return;
    var container = section("Preflight", "preflight");
    container.appendChild(el("ul", { className: "plain" }, record.preflight.map(function (check) {
      return el("li", {},
        chip(check.passed ? "passed" : "failed", check.passed ? "passed" : "failed"), " ",
        el("code", {}, check.name), " ", check.detail,
        check.fixAttempted ? el("span", { className: "muted" }, " · tried: " + check.fixAttempted) : null,
        el("span", { className: "muted small" }, " · " + check.durationMillis + " ms"));
    })));
  }

  function renderActorRebinds() {
    var rebinds = record.actorRebinds || [];
    if (!rebinds.length) return;
    var container = section("Sessions that ended", "sessions-ended");
    container.appendChild(el("ul", { className: "plain" }, rebinds.map(function (rebind) {
      var rebound = rebind.sessionId !== null && rebind.sessionId !== undefined;
      return el("li", {},
        chip(rebound ? "rebound" : "not rebound", rebound ? "passed" : "blocked"), " ",
        el("code", {}, rebind.actor), " before ", el("a", { href: "#" + itemAnchor({ scenarioId: rebind.scenarioId, id: rebind.itemId }) }, rebind.scenarioId + "/" + rebind.itemId),
        ": session " + rebind.endedSessionId + " ended; " + (rebind.launchSummary ? "launch: " + rebind.launchSummary + "; " : "") +
          (rebound ? "bound to session " + rebind.sessionId : "not bound again: " + (rebind.failure || "")),
        el("span", { className: "muted small" }, " · " + Math.round((rebind.endedAtEpochMillis - rebind.startedAtEpochMillis) / 1000) + " s"));
    })));
  }

  function lastAttempt(item) { return item.attempts.length ? item.attempts[item.attempts.length - 1] : null; }

  function keyStep(item) {
    var attempt = lastAttempt(item);
    if (!attempt || !attempt.steps.length) return null;
    var failing = attempt.steps.filter(function (s) { return s.outcome !== "passed"; });
    return { attempt: attempt, step: failing.length ? failing[0] : attempt.steps[attempt.steps.length - 1] };
  }

  var SEVERITY_RANK = { blocker: 0, major: 1, minor: 2 };

  function categoryText(item, evaluation) {
    if (!evaluation.category) return item.outcome === "flaky" ? "flaky" : "not yet categorized";
    return report.categoryTexts[evaluation.category] || evaluation.category;
  }

  function findingLines(item) {
    var lines = [];
    item.attempts.forEach(function (attempt) {
      var prefix = item.attempts.length > 1 ? "attempt " + attempt.attempt + ": " : "";
      attempt.steps.forEach(function (step) { step.failures.forEach(function (f) { lines.push(prefix + f); }); });
      attempt.steps.forEach(function (step) { if (step.stop) lines.push(prefix + step.stop.reason + ": " + step.stop.message); });
    });
    return lines;
  }

  // Failed and flaky items, and every item the evaluator categorized or the supervisor disputed,
  // whatever its outcome: a stopped item can still be a finding.
  function renderFindings() {
    var findings = record.items.filter(function (item) {
      return item.outcome === "failed" || item.outcome === "flaky" || evaluations[qualifiedId(item)] || disputes[qualifiedId(item)];
    }).map(function (item) { return { item: item, severity: (evaluations[qualifiedId(item)] || {}).severity }; });
    report.observations.forEach(function (observation) {
      var evaluation = observationEvaluations[observation.id];
      if (evaluation && evaluation.category) findings.push({ observation: observation, evaluation: evaluation, severity: evaluation.severity });
    });
    if (!findings.length) return;
    var container = section("Findings", "findings");
    findings.sort(function (a, b) { return severityRank(a.severity) - severityRank(b.severity); });
    findings.forEach(function (finding) {
      container.appendChild(finding.item ? itemFindingCard(finding.item) : observationFindingCard(finding.observation, finding.evaluation));
    });
  }

  function severityRank(severity) { return SEVERITY_RANK[severity] === undefined ? 3 : SEVERITY_RANK[severity]; }

  function itemFindingCard(item) {
    var evaluation = evaluations[qualifiedId(item)] || {};
    var dispute = disputes[qualifiedId(item)];
    var key = keyStep(item);
    var images = key ? key.step.evidence.filter(isImage) : [];
    var lines = findingLines(item);
    return el("article", { className: "card finding " + item.outcome },
      el("div", { className: "card-header" },
        chip(item.outcome, item.outcome),
        el("h3", {}, el("a", { href: "#" + itemAnchor(item) }, item.title)),
        chip(categoryText(item, evaluation), "neutral"),
        evaluation.severity ? chip(evaluation.severity, "neutral") : null,
        item.hypothesis ? chip("probe", "neutral") : null,
        dispute ? chip("disputed", "neutral") : null),
      item.hypothesis ? el("p", { className: "small muted" }, "Probes: " + item.hypothesis) : null,
      dispute ? el("p", {}, "Disputed: " + dispute.reason) : null,
      evaluation.summary ? el("p", {}, evaluation.summary) : null,
      evaluation.basis && evaluation.basis.length ? el("p", { className: "small muted" }, "Basis: " + evaluation.basis.join("; ") + (evaluation.confidence ? " (confidence: " + evaluation.confidence + ")" : "")) : null,
      lines.length ? el("ul", {}, lines.map(function (line) { return el("li", {}, line); })) : null,
      images.length ? el("div", { className: "media" }, imageFigure(images[images.length - 1], images[images.length - 1].title)) : null,
      key ? videoClip(key.step.on, key.step.startedAtEpochMillis, key.step.endedAtEpochMillis) : null);
  }

  function observationFindingCard(observation, evaluation) {
    return el("article", { className: "card finding observation" },
      el("div", { className: "card-header" },
        chip(observation.id, "neutral"),
        el("h3", {}, el("a", { href: "#observations" }, observation.actionSentence)),
        chip(report.categoryTexts[evaluation.category] || evaluation.category, "neutral"),
        evaluation.severity ? chip(evaluation.severity, "neutral") : null),
      el("p", { className: "small muted" }, observedIn(observation)),
      evaluation.summary ? el("p", {}, evaluation.summary) : null,
      evaluation.basis && evaluation.basis.length ? el("p", { className: "small muted" }, "Basis: " + evaluation.basis.join("; ")) : null);
  }

  function observedIn(observation) {
    return [observation.observed + "; " + (observation.count === 1 ? "once" : observation.count + " times") + ", in "].concat(
      observation.items.map(function (id, index) {
        return [index ? ", " : "", el("a", { href: "#item-" + id }, id)];
      }).reduce(function (all, part) { return all.concat(part); }, []));
  }

  function renderObservations() {
    if (!report.observations.length) return;
    var container = section("Observations", "observations");
    container.appendChild(el("ul", { className: "plain" }, report.observations.map(function (observation) {
      var evaluation = observationEvaluations[observation.id];
      return el("li", {},
        chip(observation.id, "neutral"), " ", el("code", {}, observation.scenarioId), " action (" + observation.actionSentence + "): ", observedIn(observation),
        evaluation ? el("div", { className: "small muted" }, evaluation.category ? "Evaluated: " + (report.categoryTexts[evaluation.category] || evaluation.category) + ", under Findings" : "Evaluated: no finding — " + evaluation.summary) : null);
    })));
  }

  function renderBlocked() {
    var blocked = record.items.filter(function (item) { return item.outcome === "blocked" || item.outcome === "stopped"; });
    if (!blocked.length) return;
    var container = section("Blocked and stopped", "blocked");
    container.appendChild(el("ul", { className: "plain" }, blocked.map(function (item) {
      var key = keyStep(item);
      var stop = key && key.step.stop;
      return el("li", {},
        chip(item.outcome, item.outcome), " ", el("a", { href: "#" + itemAnchor(item) }, qualifiedId(item)), ": ",
        item.blockedReason || (stop ? stop.reason + ": " + stop.message : item.outcome),
        stop && stop.candidates.length ? el("ul", {}, stop.candidates.slice(0, 5).map(function (c) { return el("li", { className: "small" }, el("code", {}, c)); })) : null);
    })));
  }

  function stepView(item, attempt, step) {
    var marks = [];
    if (step.judgedByCoordinates) marks.push(chip("coordinates", "neutral"));
    if (step.localeSensitive) marks.push(chip("locale-sensitive", "neutral"));
    if (step.noVisibleResponseWithinMillis !== null && step.noVisibleResponseWithinMillis !== undefined) marks.push(chip("no visible response within " + step.noVisibleResponseWithinMillis + " ms", "neutral"));
    if (step.uiSettle && step.uiSettle.settled === false) marks.push(chip("UI still changing after " + step.uiSettle.waitedMillis + " ms", "neutral"));
    var byActor = evidenceByActor(step.evidence);
    var actorNames = Object.keys(byActor);
    var actors = actorNames.length > 1 ?
      el("div", { className: "actors" }, actorNames.map(function (actor) {
        return el("div", { className: "actor-column" }, el("div", { className: "actor-name" }, actor), evidenceGroups(byActor[actor]));
      })) :
      evidenceGroups(step.evidence);
    var captured = Object.keys(step.captured || {});
    return el("li", { id: stepAnchor(item, attempt, step), className: step.outcome },
      el("div", { className: "card-header" },
        chip(step.outcome, step.outcome),
        el("span", {}, (step.on ? step.on + ": " : "") + step.sentence),
        el("span", { className: "muted small" }, duration(step.startedAtEpochMillis, step.endedAtEpochMillis)),
        marks),
      step.failures.length ? el("ul", {}, step.failures.map(function (f) { return el("li", {}, f); })) : null,
      step.stop ? el("div", {},
        el("p", {}, step.stop.reason + ": " + step.stop.message),
        step.stop.candidates.length ? el("ul", {}, step.stop.candidates.map(function (c) { return el("li", { className: "small" }, el("code", {}, c)); })) : null) : null,
      captured.length ? el("p", { className: "small muted" }, "Captured: " + captured.map(function (name) { return name + " = " + step.captured[name]; }).join(", ")) : null,
      step.operations.length ? el("details", { className: "provider" }, el("summary", {}, "Services (" + step.operations.length + ")"),
        step.operations.map(function (op) { return el("pre", {}, op.label + (op.succeeded ? "" : " (failed)") + "\n" + JSON.stringify({ request: op.request, output: op.output }, null, 2)); })) : null,
      actors,
      videoClip(step.on, step.startedAtEpochMillis, step.endedAtEpochMillis));
  }

  function filmstrip(item) {
    var attempt = lastAttempt(item);
    if (!attempt) return null;
    var images = [];
    attempt.steps.forEach(function (step) { step.evidence.filter(isImage).forEach(function (e) { images.push({ evidence: e, step: step }); }); });
    if (images.length < 2) return null;
    return el("div", { className: "filmstrip" }, images.map(function (entry) {
      var media = mediaOf(entry.evidence);
      if (!media) return null;
      var caption = "Step " + entry.step.index + " · " + entry.evidence.actor + " · " + entry.evidence.title;
      var image = el("img", { src: media.thumbnail || media.file, alt: caption, title: caption, loading: "lazy" });
      return zoomButton(image, media.file, caption);
    }));
  }

  function renderItems() {
    var container = section("Items", "items");
    record.items.forEach(function (item) {
      var details = el("details", { className: "item card", id: itemAnchor(item) },
        el("summary", {}, chip(item.outcome, item.outcome), el("strong", {}, item.title), item.hypothesis ? chip("probe", "neutral") : null, el("code", { className: "muted small" }, qualifiedId(item))));
      details.appendChild(el("p", {}, el("em", {}, item.intent)));
      if (item.hypothesis) details.appendChild(el("p", { className: "muted" }, "Probes: " + item.hypothesis));
      details.appendChild(facts([
        ["Sources", item.sources],
        ["Actors", item.actors],
        ["Platforms", item.platforms],
        ["Skipped", item.skipReason ? item.skipReason + (item.skipNeeds ? " — needs " + item.skipNeeds : "") : null],
        ["Blocked", item.blockedReason],
      ]));
      details.appendChild(el("details", { className: "provider" }, el("summary", {}, "Plan"), el("ol", {}, item.plan.map(function (line) { return el("li", {}, line); }))));
      details.appendChild(filmstrip(item) || document.createTextNode(""));
      item.attempts.forEach(function (attempt) {
        details.appendChild(el("p", { className: "small muted" }, "Attempt " + attempt.attempt + " · " + duration(attempt.startedAtEpochMillis, attempt.endedAtEpochMillis)));
        if (attempt.states.length) {
          details.appendChild(el("ul", { className: "plain small" }, attempt.states.map(function (state) {
            return el("li", {}, chip(state.reached ? "reached" : "not reached", state.reached ? "passed" : "blocked"), " given " + state.state + " on " + state.on + (state.detail ? ": " + state.detail : ""));
          })));
        }
        details.appendChild(el("ol", { className: "timeline" }, attempt.steps.map(function (step) { return stepView(item, attempt, step); })));
      });
      if (item.cleanup.length) {
        details.appendChild(el("details", { className: "provider" }, el("summary", {}, "Cleanup (" + item.cleanup.length + ")"),
          item.cleanup.map(function (op) { return el("pre", {}, op.label + (op.succeeded ? "" : " (failed)")); })));
      }
      container.appendChild(details);
    });
  }

  function renderCoverage() {
    var container = section("Coverage", "coverage");
    var coverage = record.coverage;
    if (!coverage || !coverage.checked) {
      container.appendChild(el("p", { className: "muted" }, "Not checked: no diff was given, or coverage is off."));
      return;
    }
    container.appendChild(el("p", {}, "Against " + (coverage.diffBase || "the given diff") + ": " + coverage.covered.length + " covered, " + coverage.uncovered.length + " uncovered, " + coverage.coveredByTests.length + " covered by tests, " + coverage.excluded.length + " excluded."));
    function hunks(title, list, kind) {
      if (!list.length) return null;
      return el("div", {}, el("h3", {}, title), el("ul", { className: "plain" }, list.map(function (h) { return el("li", {}, kind ? chip(kind, kind === "uncovered" ? "failed" : "neutral") : null, " ", el("code", {}, h.hunk), " ", el("span", { className: "muted" }, h.note)); })));
    }
    append(container, hunks("Uncovered", coverage.uncovered, "uncovered"));
    append(container, hunks("Covered by tests", coverage.coveredByTests, null));
    if (coverage.specSectionsUncovered.length) container.appendChild(el("p", {}, "Spec sections no item checks: " + coverage.specSectionsUncovered.join(", ")));
    if (coverage.excluded.length) container.appendChild(el("details", {}, el("summary", {}, "Excluded (" + coverage.excluded.length + ")"), hunks("Excluded", coverage.excluded, null)));
  }

  function renderSkipped() {
    var skipped = record.items.filter(function (item) { return item.outcome === "skipped"; });
    if (!skipped.length) return;
    var container = section("Skipped", "skipped");
    container.appendChild(el("ul", {}, skipped.map(function (item) {
      return el("li", {}, el("a", { href: "#" + itemAnchor(item) }, qualifiedId(item)), " (" + item.skipReason + ")", item.skipNeeds ? ": needs " + item.skipNeeds : "");
    })));
  }

  function renderCandidates() {
    if (!record.unitTestCandidates.length) return;
    var container = section("Unit-test candidates", "candidates");
    container.appendChild(el("ul", {}, record.unitTestCandidates.map(function (c) { return el("li", {}, c.expectation, el("span", { className: "muted" }, " (" + c.source + ")")); })));
  }

  function renderJudgment() {
    var judgment = report.judgment || {};
    var assumptions = (report.evaluation && report.evaluation.assumptions) || [];
    var risks = judgment.risks || [];
    var kept = judgment.keptItems || [];
    if (!assumptions.length && !risks.length && !kept.length) return;
    var container = section("Assumptions and risks", "assumptions");
    if (assumptions.length) container.appendChild(el("div", {}, el("h3", {}, "Assumptions"), el("ul", {}, assumptions.map(function (a) { return el("li", {}, a); }))));
    if (risks.length) container.appendChild(el("div", {}, el("h3", {}, "Risks"), el("ul", {}, risks.map(function (r) { return el("li", {}, r); }))));
    if (kept.length) container.appendChild(el("div", {}, el("h3", {}, "Items kept"), el("ul", {}, kept.map(function (k) { return el("li", {}, el("code", {}, k)); }))));
  }

  function openTarget() {
    var id = decodeURIComponent(location.hash.slice(1));
    if (!id) return;
    var target = document.getElementById(id);
    if (!target) return;
    for (var node = target; node; node = node.parentElement) {
      if (node.tagName === "DETAILS") node.open = true;
    }
    target.scrollIntoView();
  }

  root.textContent = "";
  renderSummary();
  renderPreflight();
  renderActorRebinds();
  renderFindings();
  renderObservations();
  renderBlocked();
  renderItems();
  renderCoverage();
  renderSkipped();
  renderCandidates();
  renderJudgment();
  root.appendChild(el("footer", {}, "Written by JetWhale " + record.environment.hostVersion + " from run " + record.runId + "."));
  window.addEventListener("hashchange", openTarget);
  openTarget();
})();
