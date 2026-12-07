import { call, json } from "./client";

/** 案例库里的一个案例 */
export type CaseView = {
  id: string;
  title: string;
  category: string;
  cause: string;
  module: string;
  rootCause: string;
  fix: string;
  confirmedBy: string;
  created: string;
  signals: string[];
};

/** 根因分类，对应后端的 Cause */
export type CauseView = { id: string; category: string; module: string; description: string };

export type CaseList = { directory: string; cases: CaseView[]; causes: CauseView[] };

/** 一次分析的概要，用于预填“保存为案例”表单 */
export type AnalysisView = {
  id: string;
  files: string[];
  question: string;
  category: string;
  cause: string;
  module: string;
  rootCause: string;
  signals: string[];
  primary: string;
};

export type SaveCaseForm = {
  analysisId: string;
  id: string;
  title: string;
  category: string;
  cause: string;
  module: string;
  rootCause: string;
  fix: string;
  confirmedBy: string;
  question: string;
  includeLogs: boolean;
  keyEvidence: string[];
};

export const listCases = () => call<CaseList>("/api/camera/cases");
export const getAnalysis = (id: string) => call<AnalysisView>(`/api/camera/analyses/${encodeURIComponent(id.trim())}`);
export const saveCase = (form: SaveCaseForm) => call<CaseView>("/api/camera/cases", json("POST", form));
export const deleteCase = (id: string) => call<void>(`/api/camera/cases/${encodeURIComponent(id)}`, { method: "DELETE" });
