import { useEffect, useState } from "react";
import { useNavigate } from "react-router-dom";
import { useAuth } from "../auth/AuthContext.jsx";
import { API_BASE, DEMO_ENABLED } from "../config.js";
import { request } from "../lib/http.js";

function describeAnalysis(result) {
  const score = Number.isFinite(Number(result.risco)) ? `${result.risco}/100` : "score indisponível";
  const level = result.nivel ? String(result.nivel).toUpperCase() : "ANÁLISE";
  return {
    title: `Triagem da chamada: ${level} — ${score}`,
    detail: result.maiorRisco || "Considere os sinais como alerta; a decisão final é sua.",
  };
}

export default function CallTriageListener() {
  const { status, user } = useAuth();
  const navigate = useNavigate();
  const [callActive, setCallActive] = useState(false);
  const [analysis, setAnalysis] = useState(null);
  const [streamError, setStreamError] = useState("");

  useEffect(() => {
    if (DEMO_ENABLED || status !== "authenticated" || !user?.email) return undefined;
    let stopped = false;
    let source = null;
    let reconnectTimer = null;

    const connect = async () => {
      try {
        const { ticket } = await request("/events/ticket", { method: "POST" });
        if (stopped) return;
        source = new EventSource(`${API_BASE}/events?ticket=${encodeURIComponent(ticket)}`);
        source.addEventListener("inicio", (event) => {
          const payload = JSON.parse(event.data);
          setCallActive(true);
          setStreamError("");
          setAnalysis({ title: "Chamada em análise", detail: payload.mensagem || "O áudio está sendo analisado em tempo real." });
          if (payload.alertId) {
            window.dispatchEvent(new CustomEvent("call-triage-started", { detail: payload }));
            navigate(`/analisar/${payload.alertId}`);
          }
        });
        source.addEventListener("chat-message", (event) => {
          window.dispatchEvent(new CustomEvent("call-chat-message", { detail: JSON.parse(event.data) }));
        });
        source.addEventListener("analise", (event) => {
          setCallActive(true);
          setAnalysis(describeAnalysis(JSON.parse(event.data)));
          setStreamError("");
        });
        source.addEventListener("fim", () => setCallActive(false));
        source.addEventListener("erro", (event) => {
          const payload = JSON.parse(event.data);
          setStreamError(payload.mensagem || "A triagem da chamada encontrou uma falha.");
        });
        source.onerror = () => {
          source?.close();
          source = null;
          if (!stopped) reconnectTimer = window.setTimeout(connect, 2500);
        };
      } catch {
        if (!stopped) reconnectTimer = window.setTimeout(connect, 5000);
      }
    };

    connect();
    return () => {
      stopped = true;
      window.clearTimeout(reconnectTimer);
      source?.close();
    };
  }, [status, user?.email, navigate]);

  if (!callActive && !streamError && !analysis) return null;
  return (
    <aside className="call-triage-banner" role="status" aria-live="polite">
      <div className="call-triage-banner__title">
        <span aria-hidden="true">{callActive ? "☎" : "⚠"}</span>
        {streamError ? "Falha na triagem" : analysis?.title || "Chamada em análise"}
      </div>
      <p>{streamError || analysis?.detail}</p>
      <small>A IA pode errar. Use o resultado como alerta, não como certeza.</small>
    </aside>
  );
}
