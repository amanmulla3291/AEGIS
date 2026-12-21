package com.aegis.bastion

import com.aegis.bastion.console.IpaAction
import com.aegis.bastion.console.IpaScript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IpaScriptTest {

    private val sample = """
        ---------------
        2 users matched
        ---------------
          dn: uid=alice,cn=users,cn=accounts,dc=bastion,dc=lan
          uid: alice
          givenname: Alice
          sn: Rao
          mail: alice@bastion.lan
          memberof: cn=ipausers,cn=groups,cn=accounts,dc=bastion,dc=lan
          memberof: cn=hpc-researchers,cn=groups,cn=accounts,dc=bastion,dc=lan
          memberof: ipaUniqueID=1234,cn=hbac,dc=bastion,dc=lan
          krbpasswordexpiration: 20270320103000Z
          nsaccountlock: FALSE

          dn: uid=bob,cn=users,cn=accounts,dc=bastion,dc=lan
          uid: bob
          givenname: Bob
          sn: Shah
          krbloginfailedcount: 3
          nsaccountlock: TRUE
        ----------------------------
        Number of entries returned 2
        ----------------------------
        @@AEGIS_GROUPS@@
        ---------------
        3 groups matched
        ---------------
          cn: admins
          cn: ipausers
          cn: hpc-researchers
        AEGIS_RC=0
    """.trimIndent()

    @Test fun parsesGroups() {
        assertEquals(listOf("admins", "hpc-researchers"), IpaScript.parseGroups(sample))
        assertEquals(2, IpaScript.parseUsers(sample).size)   // group lines are not users
    }

    @Test fun parsesUsers() {
        val users = IpaScript.parseUsers(sample)
        assertEquals(listOf("alice", "bob"), users.map { it.uid })
        val a = users[0]
        assertEquals("Alice", a.first)
        assertEquals(listOf("hpc-researchers", "ipausers"), a.groups)
        assertEquals("2027-03-20", a.passwordExpires)
        assertFalse(a.disabled)
        assertTrue(users[1].disabled)
        assertEquals(3, users[1].failedLogins)
    }

    @Test fun quotesEverything() {
        val script = IpaScript.script("admin", IpaAction.Disable("o'neil"))
        assertTrue(script.contains("ipa user-disable 'o'\\''neil'"))
        // Password comes from stdin, never the command line.
        assertTrue(script.contains("read -r AEGIS_PW"))
        assertFalse(script.contains("--password"))
    }

    @Test fun validatesCreate() {
        val ok = IpaAction.Create("jdoe", "Jane", "Doe", "jane@x.org", "hpc-researchers")
        assertTrue(IpaScript.validateCreate(ok).isEmpty())
        val bad = IpaAction.Create("J Doe;rm", "", "Doe", "nope", "Bad Group")
        assertEquals(setOf("uid", "first", "email", "group"), IpaScript.validateCreate(bad).keys)
    }

    @Test fun findsRandomPassword() {
        assertEquals("Xy7#kQ2", IpaScript.randomPassword("  Random password: Xy7#kQ2\nAEGIS_RC=0"))
    }
}
