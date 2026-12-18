// MODEL: Role = what kind of user this is. Decides what they may see/do later.
// The role is stored on the user's account (users.role), NOT chosen at login,
// so nobody can sign in "as" a role they don't have.
package com.neueda.leap.model;

public enum Role {
    CLIENT,       // self-investor who trades their own account (e.g. Joanna)
    TRADING_OPS,  // head of trading / trading operations (e.g. David)
    ANALYST,      // analyst who reviews activity and reports (e.g. Priya)
    ADMIN         // administrator who reviews client order history
}
