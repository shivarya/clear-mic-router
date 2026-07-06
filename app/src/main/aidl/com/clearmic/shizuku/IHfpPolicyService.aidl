// Runs in a Shizuku user service under the shell uid, which holds BLUETOOTH_PRIVILEGED.
package com.clearmic.shizuku;

interface IHfpPolicyService {
    // Shizuku's convention: transaction 16777114 destroys the user service process.
    void destroy() = 16777114;

    // Set the call-audio profiles (HFP + LE Audio) of every currently connected headset to
    // CONNECTION_POLICY_FORBIDDEN. Returns a JSON array of
    // {addr, name, profile, prevPolicy, ok} for everything touched, so the app can persist
    // what to restore even if this process dies.
    String applyForbid() = 2;

    // Restore CONNECTION_POLICY_ALLOWED for the devices recorded in savedJson (the string
    // previously returned by applyForbid). Returns a JSON array of {addr, profile, ok}.
    String restore(String savedJson) = 3;

    // Human-readable snapshot of connected headsets + current policies, for diagnostics.
    String dumpStatus() = 4;
}
