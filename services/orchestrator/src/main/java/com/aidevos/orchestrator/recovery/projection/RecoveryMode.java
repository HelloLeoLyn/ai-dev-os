package com.aidevos.orchestrator.recovery.projection;

/** 当前投影允许的恢复方式；仅描述能力，不执行恢复。 */
public enum RecoveryMode { NONE, WAIT, APPROVAL, RETRY, MANUAL, STOP }
