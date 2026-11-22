// Finding the user's unfinished assistant task when the page opens. The browser only remembers a task
// per tab (sessionStorage), so a new tab, a restart or cleared storage loses it, while the server still
// holds one unfinished task per user and says which in GET /status (activeTaskId). Without it the user is
// stuck behind "You already have a request in progress" with nothing to answer or cancel.

import {
  AssistantRequestError,
  getAssistantStatus,
  getTask,
  rememberTask,
  rememberedTask,
  type AssistantStatus,
  type Task,
} from "./assistant";

export type Restored =
  /** An existing task to show (the remembered one, or the one the server says is active). */
  | { kind: "task"; task: Task }
  /** Nothing to show: no task is remembered or active. */
  | { kind: "none" }
  /** A task could not be read for now (network error, 5xx, signed out): show a retry, not an empty chat. */
  | { kind: "retry" };

/** 404: the task is gone. 403: it is not this user's. Either way the remembered id is no use any more. */
function isGone(error: unknown) {
  return error instanceof AssistantRequestError && (error.status === 404 || error.status === 403);
}

/**
 * The remembered task first, then the server's active one. A remembered id is forgotten only when the server
 * says the task is gone or not ours (404/403); on a network error or a 5xx it is kept and the caller shows a
 * retry. Each task is asked for once.
 */
export async function restoreTask(status: AssistantStatus | null): Promise<Restored> {
  const remembered = rememberedTask();
  const candidates = [remembered, status?.activeTaskId ?? null].filter(
    (id, index, all): id is string => Boolean(id) && all.indexOf(id) === index,
  );
  let unreadable = false;
  for (const id of candidates) {
    try {
      const task = await getTask(id);
      rememberTask(task.id);
      return { kind: "task", task };
    } catch (error) {
      if (isGone(error)) {
        if (id === remembered) rememberTask(null);
        continue;
      }
      unreadable = true;
    }
  }
  return unreadable ? { kind: "retry" } : { kind: "none" };
}

/**
 * After the server refused a new task with 409 task_in_progress: attach the task it says is active. One
 * attempt only, never a loop: if the status has no active task, or that task cannot be read, the caller
 * keeps showing the original error.
 */
export async function recoverActiveTask(): Promise<Task | null> {
  try {
    const status = await getAssistantStatus();
    if (!status.activeTaskId) return null;
    const task = await getTask(status.activeTaskId);
    rememberTask(task.id);
    return task;
  } catch {
    return null;
  }
}
