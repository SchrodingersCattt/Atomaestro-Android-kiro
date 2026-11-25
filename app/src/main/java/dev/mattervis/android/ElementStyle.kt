package dev.mattervis.android

/**
 * MatterVis scene styling for a ball-and-stick view, derived from the upstream canonical
 * configuration (mat_viewer/config/elements.py + schema.py BUILTIN_STYLE), not generic CPK:
 *  - colours: ASE Jmol base with MatterVis's muted scene overrides (C #5E5E5E, H #DDDDDD, N #2C61AF, O #B85060, Cl #218E6A, ...)
 *  - display radius: clamp(0.22 * covalent, 0.15, 0.28) A, plus the scene overrides (C/N 0.18, O 0.17, Cl 0.24, H 0.16, ...)
 *  - H / D never draw smaller than 1.5 * bond radius (BUILTIN_STYLE min_atom_radius = None)
 *  - bond radius 0.15 A
 * The table below is a one-time dump of those upstream values (symbol,colour,covalent A,display A),
 * generated with ASE 3.29.0 against the pinned MatterVis checkout; the logic is not copied.
 */
object ElementStyle {
    /** [color] is opaque ARGB; [covalentRadius] and [displayRadius] are in Angstrom. */
    data class Style(val color: Int, val covalentRadius: Float, val displayRadius: Float)

    const val BOND_RADIUS = 0.15f
    const val HYDROGEN_MIN_RADIUS = 1.5f * BOND_RADIUS

    /** Upstream "default" entries for symbols that are not in the table. */
    val DEFAULT = Style(0xFF808080.toInt(), 1.40f, 0.18f)

    private const val RAW = """
        H,DDDDDD,0.310,0.160
        He,D9FFFF,0.280,0.150
        Li,CC80FF,1.280,0.280
        Be,C2FF00,0.960,0.211
        B,FFB5B5,0.840,0.185
        C,5E5E5E,0.770,0.180
        N,2C61AF,0.750,0.180
        O,B85060,0.730,0.170
        F,90E050,0.570,0.150
        Ne,B3E3F5,0.580,0.150
        Na,AB5CF2,1.660,0.280
        Mg,8AFF00,1.410,0.280
        Al,BFA6A6,1.210,0.266
        Si,F0C8A0,1.110,0.244
        P,FF8000,1.070,0.235
        S,FFFF30,1.050,0.231
        Cl,218E6A,0.990,0.240
        Ar,80D1E3,1.060,0.233
        K,8F40D4,2.030,0.280
        Ca,3DFF00,1.760,0.280
        Sc,E6E6E6,1.700,0.280
        Ti,BFC2C7,1.600,0.280
        V,A6A6AB,1.530,0.280
        Cr,8A99C7,1.390,0.280
        Mn,9C7AC7,1.390,0.280
        Fe,B7410E,1.240,0.220
        Co,3F5FBF,1.260,0.220
        Ni,4C8C4A,1.210,0.220
        Cu,B87333,1.320,0.220
        Zn,7D80B8,1.220,0.220
        Ga,C28F8F,1.220,0.268
        Ge,668F8F,1.200,0.264
        As,BD80E3,1.190,0.262
        Se,FFA100,1.200,0.264
        Br,A62929,1.200,0.264
        Kr,5CB8D1,1.160,0.255
        Rb,702EB0,2.200,0.280
        Sr,00FF00,1.950,0.280
        Y,94FFFF,1.900,0.280
        Zr,94E0E0,1.750,0.280
        Nb,73C2C9,1.640,0.280
        Mo,54B5B5,1.540,0.280
        Tc,3B9E9E,1.470,0.280
        Ru,248F8F,1.460,0.280
        Rh,0A7D8C,1.420,0.280
        Pd,006985,1.390,0.280
        Ag,C0C0C0,1.450,0.280
        Cd,FFD98F,1.440,0.280
        In,A67573,1.420,0.280
        Sn,668080,1.390,0.280
        Sb,9E63B5,1.390,0.280
        Te,D47A00,1.380,0.280
        I,940094,1.390,0.280
        Xe,429EB0,1.400,0.280
        Cs,57178F,2.440,0.280
        Ba,00C900,2.150,0.280
        La,70D4FF,2.070,0.280
        Ce,FFFFC7,2.040,0.280
        Pr,D9FFC7,2.030,0.280
        Nd,C7FFC7,2.010,0.280
        Pm,A3FFC7,1.990,0.280
        Sm,8FFFC7,1.980,0.280
        Eu,61FFC7,1.980,0.280
        Gd,45FFC7,1.960,0.280
        Tb,30FFC7,1.940,0.280
        Dy,1FFFC7,1.920,0.280
        Ho,00FF9C,1.920,0.280
        Er,00E675,1.890,0.280
        Tm,00D452,1.900,0.280
        Yb,00BF38,1.870,0.280
        Lu,00AB24,1.870,0.280
        Hf,4DC2FF,1.750,0.280
        Ta,4DA6FF,1.700,0.280
        W,2194D6,1.620,0.280
        Re,267DAB,1.510,0.280
        Os,266696,1.440,0.280
        Ir,175487,1.410,0.280
        Pt,D0D0E0,1.360,0.280
        Au,FFD123,1.360,0.280
        Hg,B8B8D0,1.320,0.280
        Tl,A6544D,1.450,0.280
        Pb,575961,1.460,0.280
        Bi,9E4FB5,1.480,0.280
        Po,AB5C00,1.400,0.280
        At,754F45,1.500,0.280
        Rn,428296,1.500,0.280
        Fr,420066,2.600,0.280
        Ra,007D00,2.210,0.280
        Ac,70ABFA,2.150,0.280
        Th,00BAFF,2.060,0.280
        Pa,00A1FF,2.000,0.280
        U,008FFF,1.960,0.280
        Np,0080FF,1.900,0.280
        Pu,006BFF,1.870,0.280
        Am,545CF2,1.800,0.280
        Cm,785CE3,1.690,0.280
        Bk,8A4FE3,2.000,0.280
        Cf,A136D4,2.000,0.280
        Es,B31FD4,2.000,0.280
        Fm,B31FBA,2.000,0.280
        Md,B30DA6,2.000,0.280
        No,BD0D87,2.000,0.280
        Lr,C70066,2.000,0.280
        Rf,CC0059,2.000,0.280
        Db,D1004F,2.000,0.280
        Sg,D90045,2.000,0.280
        Bh,E00038,2.000,0.280
        Hs,E6002E,2.000,0.280
        Mt,EB0026,2.000,0.280
        Ds,808080,2.000,0.280
        Rg,808080,2.000,0.280
        Cn,808080,2.000,0.280
        Nh,808080,2.000,0.280
        Fl,808080,2.000,0.280
        Mc,808080,2.000,0.280
        Lv,808080,2.000,0.280
        Ts,808080,2.000,0.280
        Og,808080,2.000,0.280
"""

    private val TABLE: Map<String, Style> = RAW.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.associate { line ->
        val f = line.split(',')
        val display = f[3].toFloat()
        val floor = if (f[0] == "H") HYDROGEN_MIN_RADIUS else 0f
        f[0] to Style(0xFF000000.toInt() or f[1].toInt(16), f[2].toFloat(), maxOf(display, floor))
    }

    /** Accepts "C", "Cl", "CL", "C1", "Cl1A", "O2-", "D" ... Unknown elements get the upstream default grey. */
    fun styleFor(symbol: String): Style {
        val key = normalize(symbol)
        return TABLE[if (key == "D") "H" else key] ?: DEFAULT
    }

    fun normalize(symbol: String): String {
        val letters = symbol.trim().takeWhile { it.isLetter() }
        if (letters.isEmpty()) return ""
        val one = letters.substring(0, 1).uppercase()
        if (letters.length >= 2) {
            val two = one + letters.substring(1, 2).lowercase()
            if (two in TABLE) return two
        }
        return one
    }
}