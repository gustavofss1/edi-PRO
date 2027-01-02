package com.edipro.videoeditor.ai

import com.edipro.videoeditor.model.ParticleAnchor
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Golden tests: expected values printed by the Python reference pipeline (validated against MediaPipe) for fixed
 * inputs, hard-coded here: synthetic tensors and images, plus the real palm and landmark model outputs for a
 * thumbs-up photo.
 */
class HandTrackMathTest {

    private class LbGolden(val w: Int, val h: Int, val sum: Double, val pixels: List<IntArray>)
    private class RawRow(val anchor: Int, val logit: Float, val values: FloatArray)
    private class CropPix(val row: Int, val col: Int, val ch: Int, val value: Double)
    private class CropGolden(val sum: Double, val sum0: Double, val pixels: List<CropPix>)

    private val anchorGolden = listOf(
        Triple(0, 0.02083333395421505f, 0.02083333395421505f),
        Triple(1, 0.02083333395421505f, 0.02083333395421505f),
        Triple(2, 0.0625f, 0.02083333395421505f),
        Triple(47, 0.9791666865348816f, 0.02083333395421505f),
        Triple(48, 0.02083333395421505f, 0.0625f),
        Triple(1151, 0.9791666865348816f, 0.9791666865348816f),
        Triple(1152, 0.0416666679084301f, 0.0416666679084301f),
        Triple(1153, 0.0416666679084301f, 0.0416666679084301f),
        Triple(1157, 0.0416666679084301f, 0.0416666679084301f),
        Triple(1158, 0.125f, 0.0416666679084301f),
        Triple(2015, 0.9583333134651184f, 0.9583333134651184f)
    )
    private val letterboxGolden = listOf(
        listOf(640, 360) to doubleArrayOf(1.0, 0.5625, 0.0, 0.21875),
        listOf(360, 640) to doubleArrayOf(0.5625, 1.0, 0.21875, 0.0),
        listOf(333, 500) to doubleArrayOf(0.6666666666666666, 1.0, 0.16666666666666666, 0.0),
        listOf(1000, 999) to doubleArrayOf(1.0, 1.0, 0.0, 0.0),
        listOf(61, 37) to doubleArrayOf(1.0, 0.6041666666666666, 0.0, 0.19791666666666666),
        listOf(500, 300) to doubleArrayOf(1.0, 0.5989583333333334, 0.0, 0.19791666666666666),
        listOf(383, 192) to doubleArrayOf(1.0, 0.5, 0.0, 0.25)
    )
    private val letterboxTensorGolden = listOf(
        LbGolden(61, 37, 32486.451721268706, listOf(intArrayOf(0, 0, 0, 0), intArrayOf(96, 96, 0, 9), intArrayOf(96, 96, 1, 4), intArrayOf(96, 96, 2, 160), intArrayOf(40, 17, 1, 13), intArrayOf(150, 180, 2, 195), intArrayOf(100, 3, 0, 62), intArrayOf(191, 191, 1, 0), intArrayOf(77, 130, 2, 154), intArrayOf(120, 60, 0, 208))),
        LbGolden(500, 300, 32978.9380569607, listOf(intArrayOf(0, 0, 0, 0), intArrayOf(96, 96, 0, 164), intArrayOf(96, 96, 1, 127), intArrayOf(96, 96, 2, 180), intArrayOf(40, 17, 1, 156), intArrayOf(150, 180, 2, 95), intArrayOf(100, 3, 0, 37), intArrayOf(191, 191, 1, 0), intArrayOf(77, 130, 2, 154), intArrayOf(120, 60, 0, 207))),
        LbGolden(37, 61, 31623.73403178528, listOf(intArrayOf(0, 0, 0, 0), intArrayOf(96, 96, 0, 217), intArrayOf(96, 96, 1, 112), intArrayOf(96, 96, 2, 104), intArrayOf(40, 17, 1, 0), intArrayOf(150, 180, 2, 0), intArrayOf(100, 3, 0, 0), intArrayOf(191, 191, 1, 0), intArrayOf(77, 130, 2, 97), intArrayOf(120, 60, 0, 160))),
        LbGolden(383, 192, 27690.92223084811, listOf(intArrayOf(0, 0, 0, 0), intArrayOf(96, 96, 0, 98), intArrayOf(96, 96, 1, 166), intArrayOf(96, 96, 2, 161), intArrayOf(40, 17, 1, 0), intArrayOf(150, 180, 2, 0), intArrayOf(100, 3, 0, 103), intArrayOf(191, 191, 1, 0), intArrayOf(77, 130, 2, 74), intArrayOf(120, 60, 0, 202)))
    )
    private val rawRows = listOf(
        RawRow(596, 3.0f, floatArrayOf(4.0f, -3.0f, 40.0f, 38.0f, -15.424027442932129f, 6.105438709259033f, -3.1136131286621094f, 14.267929077148438f, 13.998790740966797f, -11.370369911193848f, -11.176787376403809f, 15.093608856201172f, 22.906967163085938f, 18.796630859375f, -7.109136581420898f, 0.04975627735257149f, 9.173147201538086f, 10.635101318359375f)),
        RawRow(597, 2.0f, floatArrayOf(3.0f, -2.0f, 42.0f, 40.0f, -6.487462043762207f, 3.0598092079162598f, 0.15415826439857483f, -24.31157684326172f, 13.64133071899414f, 19.13205909729004f, -6.755700588226318f, 5.769808769226074f, -21.230937957763672f, -6.558799743652344f, 21.657005310058594f, 7.568907260894775f, -5.139871120452881f, 14.436507225036621f)),
        RawRow(598, 1.0f, floatArrayOf(-3.5f, -2.5f, 39.0f, 41.0f, -9.158193588256836f, 3.404932737350464f, 18.456369400024414f, -3.191328763961792f, 15.107381820678711f, -17.81165885925293f, 10.213048934936523f, 10.22906494140625f, -14.060394287109375f, 21.24338150024414f, -2.8929622173309326f, 20.465797424316406f, -22.009538650512695f, -15.785645484924316f)),
        RawRow(1748, 0.5f, floatArrayOf(2.0f, 1.0f, 30.0f, 28.0f, -22.63223648071289f, 8.744047164916992f, 4.731238842010498f, 1.6655081510543823f, -22.833797454833984f, 3.0716540813446045f, -8.51657772064209f, 0.14834165573120117f, -19.405284881591797f, 5.35968542098999f, 3.297232151031494f, -24.66179656982422f, 5.8720855712890625f, 20.606143951416016f)),
        RawRow(1750, -0.20000000298023224f, floatArrayOf(1.0f, 1.0f, 29.0f, 27.0f, 14.526206970214844f, 24.60407257080078f, 22.940088272094727f, 14.598206520080566f, -10.737451553344727f, 6.245835304260254f, -1.0953102111816406f, -15.216240882873535f, -5.884127616882324f, -22.306316375732422f, -2.4175796508789062f, 24.100236892700195f, -18.80286407470703f, -19.030954360961914f)),
        RawRow(1355, 150.0f, floatArrayOf(-1.0f, 0.5f, 26.0f, 33.0f, 11.926153182983398f, 4.3651814460754395f, -1.4183732271194458f, -19.643659591674805f, -13.539072036743164f, 19.998260498046875f, -4.162322998046875f, 1.7925831079483032f, -24.689573287963867f, -9.967914581298828f, -3.155341386795044f, 5.607450008392334f, 20.90990447998047f, 6.2868332862854f))
    )
    private val decodedGolden = listOf(
        doubleArrayOf(0.9525741338729858, 0.3541666865348816, 0.4062499701976776, 0.5625, 0.6041666269302368, 0.3571665287017822, 0.5526324510574341, 0.4212832748889923, 0.5951454639434814, 0.5104103684425354, 0.46161264181137085, 0.37928757071495056, 0.5994458794593811, 0.5568071007728577, 0.6187324523925781, 0.4004732370376587, 0.5210924744606018, 0.48527681827545166, 0.5762244462966919),
        doubleArrayOf(0.8807970285415649, 0.34375, 0.4062499701976776, 0.5625, 0.6145833134651184, 0.40371114015579224, 0.5367698073387146, 0.4383029043674469, 0.3942105174064636, 0.5085486173629761, 0.6204794645309448, 0.40231406688690186, 0.5508844256401062, 0.326922208070755, 0.48667290806770325, 0.5502969026565552, 0.560254693031311, 0.4107298254966736, 0.596023440361023),
        doubleArrayOf(0.7310585975646973, 0.359375, 0.4010416567325592, 0.5625, 0.6145833134651184, 0.431467741727829, 0.5385673642158508, 0.5752936005592346, 0.5042117834091187, 0.5578509569168091, 0.4280642569065094, 0.5323596000671387, 0.574109673500061, 0.4059354364871979, 0.6314759254455566, 0.46409913897514343, 0.627426028251648, 0.3645336329936981, 0.43861639499664307),
        doubleArrayOf(1.0, 0.7187500596046448, 0.125, 0.8541666865348816, 0.296875, 0.853782057762146, 0.23106864094734192, 0.7842793464660645, 0.10602260380983353, 0.7211506962776184, 0.31249094009399414, 0.769987940788269, 0.21766969561576843, 0.6630751490592957, 0.1564171016216278, 0.7752326130867004, 0.23753879964351654, 0.9005724191665649, 0.2410772442817688),
        doubleArrayOf(0.622459352016449, 0.2239583134651184, 0.6406249403953552, 0.3802083134651184, 0.7864583134651184, 0.17379042506217957, 0.7538752555847168, 0.31630852818489075, 0.7170078158378601, 0.172740638256073, 0.7243314981460571, 0.24730947613716125, 0.709105908870697, 0.19059747457504272, 0.7362483143806458, 0.30883973836898804, 0.5798864364624023, 0.3222504258155823, 0.8156569600105286)
    )
    private val nmsGolden = listOf(
        doubleArrayOf(1.0, 0.7187500596046448, 0.125, 0.8541666865348816, 0.296875, 0.853782057762146, 0.23106864094734192, 0.7842793464660645, 0.10602260380983353, 0.7211506962776184, 0.31249094009399414, 0.769987940788269, 0.21766969561576843, 0.6630751490592957, 0.1564171016216278, 0.7752326130867004, 0.23753879964351654, 0.9005724191665649, 0.2410772442817688),
        doubleArrayOf(0.9525741338729858, 0.35207363963127136, 0.40476521849632263, 0.5624999403953552, 0.6107139587402344, 0.3943345844745636, 0.5431745648384094, 0.4710336923599243, 0.5002079010009766, 0.5232951045036316, 0.5066143274307251, 0.4308336079120636, 0.5755438208580017, 0.43483924865722656, 0.5770072937011719, 0.4700709879398346, 0.5648565888404846, 0.4252513349056244, 0.5437958836555481),
        doubleArrayOf(0.622459352016449, 0.2239583283662796, 0.6406249403953552, 0.3802083134651184, 0.7864583134651184, 0.17379042506217957, 0.7538752555847168, 0.31630852818489075, 0.7170078158378601, 0.172740638256073, 0.7243314981460571, 0.24730947613716125, 0.709105908870697, 0.19059747457504272, 0.7362483143806458, 0.30883973836898804, 0.5798864364624023, 0.3222504258155823, 0.8156569600105286)
    )
    private val unletterboxedGolden = listOf(
        doubleArrayOf(0.7187500596046448, -0.1666666716337204, 0.8541666865348816, 0.1388888955116272, 0.853782057762146, 0.021899806335568428, 0.7842793464660645, -0.20040425658226013, 0.7211506962776184, 0.16665056347846985, 0.769987940788269, -0.0019205411663278937, 0.6630751490592957, -0.11081404238939285, 0.7752326130867004, 0.03340230882167816, 0.9005724191665649, 0.03969287872314453),
        doubleArrayOf(0.35207363963127136, 0.33069372177124023, 0.5624999403953552, 0.6968247890472412, 0.3943345844745636, 0.5767548084259033, 0.4710336923599243, 0.5003696084022522, 0.5232951045036316, 0.5117588043212891, 0.4308336079120636, 0.6343001127243042, 0.43483924865722656, 0.63690185546875, 0.4700709879398346, 0.6153005957603455, 0.4252513349056244, 0.5778593420982361),
        doubleArrayOf(0.2239583283662796, 0.7499998807907104, 0.3802083134651184, 1.0092592239379883, 0.17379042506217957, 0.95133376121521, 0.31630852818489075, 0.8857916593551636, 0.172740638256073, 0.8988115787506104, 0.24730947613716125, 0.8717438578605652, 0.19059747457504272, 0.919996976852417, 0.30883973836898804, 0.6420203447341919, 0.3222504258155823, 1.0611679553985596)
    )
    private val roiGolden = doubleArrayOf(0.713220477104187, 0.06604122370481491, 0.44687503576278687, 0.7944445013999939, -2.1213731385148016)
    private val roi2Golden = doubleArrayOf(0.5563568472862244, 0.46382802724838257, 0.5471083521842957, 0.9726371169090271, 1.2945454862302095)
    private val transformGolden = doubleArrayOf(0.4543558673606802, 0.48527367190732673, 0.52, 0.9244444444444445, 0.7)
    private val lmroiGolden = doubleArrayOf(0.4411541223526001, 0.5503939986228943, 0.5190775990486145, 0.922804594039917, 0.4746218122601962)
    private val lmroi2Golden = doubleArrayOf(0.30144646763801575, 0.4087360203266144, 0.6051083207130432, 0.4538312554359436, -2.598945450341624)
    private val projGolden = doubleArrayOf(0.3821994662284851, 0.8065812587738037, 0.3347374200820923, 0.6961100101470947, 0.3206389546394348, 0.5694331526756287, 0.3212495446205139, 0.46046149730682373, 0.32660698890686035, 0.3702109456062317, 0.40711209177970886, 0.5091612339019775, 0.4293856620788574, 0.3915787935256958, 0.44534021615982056, 0.3162519335746765, 0.45955634117126465, 0.2475041151046753, 0.4654430150985718, 0.5220981240272522, 0.499417245388031, 0.39692074060440063, 0.5212222337722778, 0.3177964687347412, 0.539550244808197, 0.25183019042015076, 0.5109696984291077, 0.5651484727859497, 0.5496907234191895, 0.4586922228336334, 0.5738691091537476, 0.38892853260040283, 0.594570517539978, 0.33232277631759644, 0.5489075183868408, 0.6185752153396606, 0.5888984799385071, 0.5439982414245605, 0.6137117147445679, 0.4901740252971649, 0.6367865204811096, 0.44292888045310974)
    private val normRadGolden = listOf(0.0 to 0.0, 3.5 to -2.7831853071795862, -3.5 to 2.7831853071795862, 7.0 to 0.7168146928204138, -7.0 to -0.7168146928204138, 3.141592653589793 to -3.141592653589793, -3.141592653589793 to -3.141592653589793, 10.0 to -2.5663706143591725)
    private val cropS1Golden = CropGolden(75115.0373579018, 25926.085193273146, listOf(CropPix(0, 0, 0, 0.0), CropPix(0, 223, 1, 0.1388542205095291), CropPix(112, 112, 0, 0.4535667300224304), CropPix(112, 112, 1, 0.5197610855102539), CropPix(112, 112, 2, 0.5933516025543213), CropPix(37, 190, 2, 0.27229535579681396), CropPix(200, 15, 1, 0.7725782990455627), CropPix(223, 223, 0, 0.19792842864990234), CropPix(150, 80, 2, 0.18267491459846497), CropPix(5, 100, 0, 0.3393147885799408)))
    private val cropS2Golden = CropGolden(26696.15689741275, 9089.95557093787, listOf(CropPix(0, 0, 0, 0.0), CropPix(0, 223, 1, 0.0), CropPix(112, 112, 0, 0.04503859207034111), CropPix(112, 112, 1, 0.40735089778900146), CropPix(112, 112, 2, 0.13787107169628143), CropPix(37, 190, 2, 0.0), CropPix(200, 15, 1, 0.39231687784194946), CropPix(223, 223, 0, 0.0), CropPix(150, 80, 2, 0.5498842597007751), CropPix(5, 100, 0, 0.0)))

    // thumb_up.jpg (382x406): the real palm model's rows above the score threshold, and its landmark output.
    private val realW = 382
    private val realH = 406
    private val realRows = listOf(
        RawRow(1614, 1.010012149810791f, floatArrayOf(11.419974327087402f, 1.5799165964126587f, 56.80977249145508f, 56.844383239746094f, 32.49855041503906f, 21.21302032470703f, -3.644045352935791f, -14.856901168823242f, -8.758777618408203f, -1.0071392059326172f, -12.05592155456543f, 13.56817626953125f, -13.566839218139648f, 28.11001968383789f, 32.049072265625f, -3.718313694000244f, 23.295948028564453f, -24.973262786865234f)),
        RawRow(1615, 2.1389052867889404f, floatArrayOf(11.629159927368164f, 1.5030100345611572f, 57.242820739746094f, 57.24776840209961f, 32.73001480102539f, 21.500776290893555f, -3.752108573913574f, -14.597885131835938f, -9.056425094604492f, -0.6906650066375732f, -12.080501556396484f, 13.667888641357422f, -13.740480422973633f, 28.174654006958008f, 32.87046813964844f, -4.116918563842773f, 23.612167358398438f, -25.149438858032227f)),
        RawRow(1616, 0.1655343770980835f, floatArrayOf(11.66671085357666f, 1.4042470455169678f, 58.615196228027344f, 58.56456756591797f, 32.99656295776367f, 21.52513885498047f, -4.185096263885498f, -14.584257125854492f, -9.05411148071289f, -0.9457240104675293f, -12.13113021850586f, 13.49801254272461f, -14.03167724609375f, 28.222326278686523f, 32.66860580444336f, -3.922307014465332f, 23.366872787475586f, -25.36940574645996f)),
        RawRow(1620, 2.94459867477417f, floatArrayOf(-3.8860390186309814f, 1.3908586502075195f, 57.72932815551758f, 57.76429748535156f, 16.140491485595703f, 21.891719818115234f, -17.48074722290039f, -15.407060623168945f, -23.168380737304688f, -1.1623260974884033f, -26.82479476928711f, 13.74478530883789f, -28.598363876342773f, 28.5244197845459f, 15.848514556884766f, -2.8173739910125732f, 7.904504776000977f, -25.318458557128906f)),
        RawRow(1621, 3.1773014068603516f, floatArrayOf(-4.033721923828125f, 1.3679910898208618f, 58.09379577636719f, 58.101524353027344f, 16.007640838623047f, 22.36961555480957f, -17.25476837158203f, -14.922304153442383f, -23.354116439819336f, -0.8086824417114258f, -26.907426834106445f, 13.907710075378418f, -28.93105697631836f, 28.68486213684082f, 16.116762161254883f, -3.05964994430542f, 7.773225784301758f, -25.30535316467285f)),
        RawRow(1622, 0.8773503303527832f, floatArrayOf(-3.7646279335021973f, 1.2402094602584839f, 58.68514633178711f, 58.63761520385742f, 16.295265197753906f, 22.5035400390625f, -17.018657684326172f, -14.672027587890625f, -22.959569931030273f, -0.9299294948577881f, -26.49576759338379f, 13.705474853515625f, -28.74251937866211f, 28.459640502929688f, 15.644168853759766f, -2.780093193054199f, 7.3602190017700195f, -25.198022842407227f)),
        RawRow(1693, 1.4344881772994995f, floatArrayOf(-3.9348556995391846f, -14.27554988861084f, 58.518592834472656f, 58.52381896972656f, 17.0775146484375f, 6.66054630279541f, -18.37318992614746f, -31.910234451293945f, -24.07111167907715f, -17.118345260620117f, -27.186960220336914f, -1.9781951904296875f, -29.08757209777832f, 12.704988479614258f, 16.6180477142334f, -18.181976318359375f, 6.203892230987549f, -40.38898849487305f))
    )
    private val realDetGolden = doubleArrayOf(0.9599711298942566, 0.36424383521080017, 0.3984473943710327, 0.6842104196548462, 0.7000953555107117, 0.6381029486656189, 0.6561201214790344, 0.44518744945526123, 0.4634244740009308, 0.4143800437450409, 0.5367230176925659, 0.39592063426971436, 0.6132732033729553, 0.38567596673965454, 0.6897414326667786, 0.6367348432540894, 0.5250239968299866, 0.5877850651741028, 0.4109404385089874)
    private val realRoiGolden = doubleArrayOf(0.3847953975200653, 0.47485899925231934, 0.8335590958595276, 0.7842846512794495, -1.0548340415288053)
    private val realLandmarks = floatArrayOf(102.54667663574219f, 199.6593780517578f, -6.587975076399744e-05f, 131.11041259765625f, 181.45712280273438f, -10.261700630187988f, 150.94818115234375f, 150.9358673095703f, -14.376314163208008f, 161.80511474609375f, 121.77395629882812f, -16.86602020263672f, 178.13143920898438f, 105.13735961914062f, -17.349353790283203f, 112.9425277709961f, 116.55476379394531f, -8.012866020202637f, 102.93726348876953f, 103.6630859375f, -15.728114128112793f, 111.2205581665039f, 130.0379180908203f, -17.970314025878906f, 115.57026672363281f, 137.01234436035156f, -18.106338500976562f, 91.05844116210938f, 125.0499267578125f, -5.1679582595825195f, 84.01724243164062f, 116.1313705444336f, -12.307784080505371f, 97.46925354003906f, 146.32574462890625f, -11.942659378051758f, 100.8919906616211f, 141.0152130126953f, -10.131181716918945f, 72.48233795166016f, 133.82142639160156f, -3.9397614002227783f, 66.36204528808594f, 127.73062896728516f, -11.273650169372559f, 80.26020812988281f, 151.73361206054688f, -8.564552307128906f, 84.62409973144531f, 145.4302520751953f, -5.126704692840576f, 55.44285202026367f, 142.7575225830078f, -3.587738513946533f, 51.20249938964844f, 139.86041259765625f, -7.0381855964660645f, 63.888999938964844f, 155.38621520996094f, -4.655678749084473f, 68.44186401367188f, 155.49424743652344f, -1.8982346057891846f)
    private val realPtsGolden = doubleArrayOf(0.6511760950088501, 0.6550741791725159, 0.6447007060050964, 0.5366410613059998, 0.582330584526062, 0.42350244522094727, 0.5078719854354858, 0.34006285667419434, 0.4839969277381897, 0.2616029977798462, 0.40126875042915344, 0.47985658049583435, 0.34117159247398376, 0.48805785179138184, 0.441749632358551, 0.5083919763565063, 0.4723104238510132, 0.5071929097175598, 0.3885876536369324, 0.5611786842346191, 0.34679266810417175, 0.5672162771224976, 0.46922338008880615, 0.5784072279930115, 0.45831823348999023, 0.5588098764419556, 0.38287433981895447, 0.6329038143157959, 0.35192301869392395, 0.6410215497016907, 0.45513251423835754, 0.6401585340499878, 0.4427416920661926, 0.6159799098968506, 0.3805150091648102, 0.700233519077301, 0.3633524775505066, 0.7081428170204163, 0.43689844012260437, 0.6963262557983398, 0.4456070065498352, 0.6826472282409668)
    private val realNextRoiGolden = doubleArrayOf(0.4723462164402008, 0.5376636385917664, 0.8339252471923828, 0.7846291661262512, -1.196897155588951)

    /** Whole-tensor checksums: sum(byte * ((i % 9973) + 1)) and sum(byte) over the 192x192x3 letterbox bytes. */
    private val letterboxChecksums = listOf(
        Triple(listOf(61, 37), 41848090595L, 8284045L),
        Triple(listOf(500, 300), 42055586822L, 8409629L),
        Triple(listOf(37, 61), 40146706004L, 8064052L),
        Triple(listOf(383, 192), 34956151883L, 7061185L),
        Triple(listOf(192, 192), 69585511590L, 14048512L),
        Triple(listOf(50, 192), 18085115492L, 3636800L)
    )

    private fun synth(w: Int, h: Int): IntArray = IntArray(w * h) { i ->
        val x = i % w
        val y = i / w
        val r = (x * 7 + y * 3) % 256
        val g = (x * 2 + y * 11) % 256
        val b = (x * x + y) % 256
        (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun near(expected: Double, actual: Double, tol: Double, what: String) {
        assertTrue(abs(expected - actual) <= tol, "$what: expected $expected, got $actual (tol $tol)")
    }

    @Test
    fun anchorsMatchReference() {
        val a = HandTrackMath.anchors
        assertEquals(HandTrackMath.ANCHOR_COUNT * 2, a.size)
        for ((i, x, y) in anchorGolden) {
            assertEquals(x, a[2 * i], "anchor $i x")
            assertEquals(y, a[2 * i + 1], "anchor $i y")
        }
    }

    @Test
    fun letterboxParamsMatchReference() {
        for ((size, expected) in letterboxGolden) {
            val lb = HandTrackMath.letterbox(size[0], size[1])
            near(expected[0], lb.scaleXNorm, 1e-12, "$size sx")
            near(expected[1], lb.scaleYNorm, 1e-12, "$size sy")
            near(expected[2], lb.padXNorm, 1e-12, "$size px")
            near(expected[3], lb.padYNorm, 1e-12, "$size py")
        }
    }

    @Test
    fun letterboxTensorIsBytewisePil() {
        val out = FloatArray(192 * 192 * 3)
        for (g in letterboxTensorGolden) {
            val lb = HandTrackMath.letterbox(g.w, g.h)
            HandTrackMath.fillPalmInput(synth(g.w, g.h), g.w, g.h, lb, out)
            var sum = 0.0
            for (v in out) sum += v.toDouble()
            near(g.sum, sum, 1e-3, "tensor sum ${g.w}x${g.h}")
            for (p in g.pixels) {
                val v = (out[(p[0] * 192 + p[1]) * 3 + p[2]] * 255f).roundToInt()
                assertEquals(p[3], v, "tensor ${g.w}x${g.h} at (${p[0]}, ${p[1]}, ${p[2]})")
            }
        }
        for ((size, weighted, plain) in letterboxChecksums) {
            val lb = HandTrackMath.letterbox(size[0], size[1])
            HandTrackMath.fillPalmInput(synth(size[0], size[1]), size[0], size[1], lb, out)
            var cs = 0L
            var s = 0L
            for (i in out.indices) {
                val b = (out[i] * 255f).roundToInt().toLong()
                cs += b * ((i % 9973) + 1)
                s += b
            }
            assertEquals(plain, s, "byte sum $size")
            assertEquals(weighted, cs, "weighted checksum $size")
        }
    }

    private fun rawTensors(): Pair<FloatArray, FloatArray> {
        val boxes = FloatArray(HandTrackMath.ANCHOR_COUNT * HandTrackMath.RAW_BOX_STRIDE)
        val scores = FloatArray(HandTrackMath.ANCHOR_COUNT) { -10f }
        for (row in rawRows) {
            scores[row.anchor] = row.logit
            row.values.copyInto(boxes, row.anchor * HandTrackMath.RAW_BOX_STRIDE)
        }
        return boxes to scores
    }

    private fun assertDetection(expected: DoubleArray, d: HandTrackMath.PalmDetection, what: String, tol: Double = 1e-6) {
        near(expected[0], d.score.toDouble(), tol, "$what score")
        near(expected[1], d.xMin.toDouble(), tol, "$what xMin")
        near(expected[2], d.yMin.toDouble(), tol, "$what yMin")
        near(expected[3], d.xMax.toDouble(), tol, "$what xMax")
        near(expected[4], d.yMax.toDouble(), tol, "$what yMax")
        for (k in 0 until 14) near(expected[5 + k], d.keypoints[k].toDouble(), tol, "$what kp$k")
    }

    @Test
    fun palmDecodeNmsAndUnletterboxMatchReference() {
        val (boxes, scores) = rawTensors()
        val decoded = HandTrackMath.decodePalms(boxes, scores)
        assertEquals(decodedGolden.size, decoded.size)
        for (i in decoded.indices) assertDetection(decodedGolden[i], decoded[i], "decoded $i")
        val nms = HandTrackMath.weightedNms(decoded)
        assertEquals(nmsGolden.size, nms.size)
        for (i in nms.indices) assertDetection(nmsGolden[i], nms[i], "nms $i")
        val lb = HandTrackMath.letterbox(640, 360)
        val un = HandTrackMath.detectPalms(boxes, scores, lb)
        assertEquals(unletterboxedGolden.size, un.size)
        for (i in un.indices) {
            val e = unletterboxedGolden[i]
            val d = un[i]
            near(e[0], d.xMin.toDouble(), 1e-6, "un $i xMin")
            near(e[1], d.yMin.toDouble(), 1e-6, "un $i yMin")
            near(e[2], d.xMax.toDouble(), 1e-6, "un $i xMax")
            near(e[3], d.yMax.toDouble(), 1e-6, "un $i yMax")
            for (k in 0 until 14) near(e[4 + k], d.keypoints[k].toDouble(), 1e-6, "un $i kp$k")
        }
        // The clipped sigmoid: a huge logit saturates at exactly 1.
        assertEquals(1.0, HandTrackMath.sigmoidClipped(150f), 0.0)
    }

    private fun assertRoi(expected: DoubleArray, roi: HandTrackMath.HandRoi, what: String, tol: Double) {
        near(expected[0], roi.xCenter, tol, "$what xc")
        near(expected[1], roi.yCenter, tol, "$what yc")
        near(expected[2], roi.width, tol, "$what w")
        near(expected[3], roi.height, tol, "$what h")
        near(expected[4], roi.rotation, tol, "$what rot")
    }

    @Test
    fun detectionToRoiMatchesReference() {
        val (boxes, scores) = rawTensors()
        val un = HandTrackMath.detectPalms(boxes, scores, HandTrackMath.letterbox(640, 360))
        assertRoi(roiGolden, HandTrackMath.detectionToRoi(un[0], 640, 360), "roi", 2e-6)
        assertRoi(roi2Golden, HandTrackMath.detectionToRoi(un[1], 640, 360), "roi2", 2e-6)
        val t = HandTrackMath.transformRect(HandTrackMath.HandRoi(0.4, 0.6, 0.2, 0.3, 0.7), 640, 360, 2.6, -0.5)
        assertRoi(transformGolden, t, "transform", 1e-12)
        for ((a, e) in normRadGolden) near(e, HandTrackMath.normRad(a), 1e-12, "normRad($a)")
    }

    private fun landmarkInput(): FloatArray {
        val base = listOf(
            112 to 190, 80 to 170, 60 to 140, 48 to 112, 40 to 88, 88 to 110, 84 to 76, 82 to 54, 80 to 34,
            112 to 104, 112 to 66, 112 to 42, 112 to 22, 134 to 108, 138 to 74, 140 to 52, 142 to 34,
            154 to 116, 162 to 90, 166 to 72, 170 to 56
        )
        val lm = FloatArray(63)
        for ((k, p) in base.withIndex()) {
            lm[3 * k] = (p.first + 0.37 * k).toFloat()
            lm[3 * k + 1] = (p.second - 0.21 * k).toFloat()
            lm[3 * k + 2] = (-2.0 * k).toFloat()
        }
        return lm
    }

    @Test
    fun landmarkProjectionAndNextRoiMatchReference() {
        val lm = landmarkInput()
        val pts = HandTrackMath.projectLandmarks(lm, HandTrackMath.HandRoi(0.45, 0.55, 0.5, 0.8, 0.4))
        assertEquals(42, pts.size)
        for (i in 0 until 42) near(projGolden[i], pts[i].toDouble(), 1e-6, "proj $i")
        val golden = FloatArray(42) { projGolden[it].toFloat() }
        assertRoi(lmroiGolden, HandTrackMath.landmarksToRoi(golden, 640, 360), "lmroi", 5e-6)
        val pts2 = HandTrackMath.projectLandmarks(lm, HandTrackMath.HandRoi(0.3, 0.4, 0.3, 0.55, -2.2))
        assertRoi(lmroi2Golden, HandTrackMath.landmarksToRoi(pts2, 480, 640), "lmroi2", 1e-5)
    }

    @Test
    fun rotatedRoiSamplingMatchesReference() {
        val w = 80
        val h = 60
        val img = synth(w, h)
        val out = FloatArray(224 * 224 * 3)
        for ((roi, g) in listOf(
            HandTrackMath.HandRoi(0.52, 0.47, 0.6, 0.8, 0.35) to cropS1Golden,
            HandTrackMath.HandRoi(0.2, 0.9, 1.3, 1.7, -2.6) to cropS2Golden
        )) {
            HandTrackMath.sampleRotatedRoi(img, w, h, roi, out)
            var sum = 0.0
            var sum0 = 0.0
            for (i in out.indices) {
                sum += out[i]
                if (i % 3 == 0) sum0 += out[i]
            }
            near(g.sum, sum, 2e-3, "crop sum")
            near(g.sum0, sum0, 1e-3, "crop sum0")
            for (p in g.pixels) {
                near(p.value, out[(p.row * 224 + p.col) * 3 + p.ch].toDouble(), 1e-6, "crop (${p.row}, ${p.col}, ${p.ch})")
            }
        }
    }

    @Test
    fun realPhotoMatchesReference() {
        val boxes = FloatArray(HandTrackMath.ANCHOR_COUNT * HandTrackMath.RAW_BOX_STRIDE)
        val scores = FloatArray(HandTrackMath.ANCHOR_COUNT) { -10f }
        for (row in realRows) {
            scores[row.anchor] = row.logit
            row.values.copyInto(boxes, row.anchor * HandTrackMath.RAW_BOX_STRIDE)
        }
        val palms = HandTrackMath.detectPalms(boxes, scores, HandTrackMath.letterbox(realW, realH))
        assertEquals(1, palms.size, "one hand in the photo")
        val d = palms[0]
        near(realDetGolden[0], d.score.toDouble(), 1e-6, "real score")
        near(realDetGolden[1], d.xMin.toDouble(), 1e-6, "real xMin")
        near(realDetGolden[2], d.yMin.toDouble(), 1e-6, "real yMin")
        near(realDetGolden[3], d.xMax.toDouble(), 1e-6, "real xMax")
        near(realDetGolden[4], d.yMax.toDouble(), 1e-6, "real yMax")
        for (k in 0 until 14) near(realDetGolden[5 + k], d.keypoints[k].toDouble(), 1e-6, "real kp$k")
        val roi = HandTrackMath.detectionToRoi(d, realW, realH)
        assertRoi(realRoiGolden, roi, "real roi", 2e-6)
        val refRoi = HandTrackMath.HandRoi(realRoiGolden[0], realRoiGolden[1], realRoiGolden[2], realRoiGolden[3], realRoiGolden[4])
        val pts = HandTrackMath.projectLandmarks(realLandmarks, refRoi)
        for (i in 0 until 42) near(realPtsGolden[i], pts[i].toDouble(), 1e-6, "real landmark $i")
        val golden = FloatArray(42) { realPtsGolden[it].toFloat() }
        assertRoi(realNextRoiGolden, HandTrackMath.landmarksToRoi(golden, realW, realH), "real next roi", 5e-6)

        // Thumbs-up: the thumb is extended, the other fingers are curled into the palm.
        val px = HandTrackMath.landmarksToPixels(pts, realW, realH)
        val f = HandTrackMath.handFrame(px)
        assertTrue(roi.containsPx(f.centerX.toDouble(), f.centerY.toDouble(), realW, realH), "the ROI holds the palm")
        assertEquals(ParticleAnchor.THUMB_TIP, HandTrackMath.nearestFingertip(px, px[8] + 4f, px[9] - 3f))
        // A click on the fist stays on the clicked spot: the curled fingertips under it are not snapped to.
        assertEquals(ParticleAnchor.POINT, HandTrackMath.nearestFingertip(px, f.centerX, f.centerY))
        assertEquals(ParticleAnchor.POINT, HandTrackMath.nearestFingertip(px, px[32], px[33]))
    }

    // ------------------------------------------------------------------------------------------------
    // Hand frame
    // ------------------------------------------------------------------------------------------------

    /** A frontal right hand in pixels (palm length 100, palm width 80), wrist at the bottom, fingers up. */
    private fun canonicalHand(): FloatArray {
        val pts = listOf(
            0f to 0f, -30f to -20f, -48f to -45f, -60f to -68f, -70f to -88f,
            -40f to -95f, -44f to -130f, -46f to -152f, -47f to -170f,
            -12f to -100f, -12f to -140f, -12f to -165f, -12f to -185f,
            16f to -96f, 18f to -132f, 19f to -155f, 20f to -173f,
            40f to -86f, 46f to -112f, 50f to -128f, 53f to -142f
        )
        val out = FloatArray(42)
        for ((i, p) in pts.withIndex()) {
            out[2 * i] = p.first
            out[2 * i + 1] = p.second
        }
        return out
    }

    private fun similarity(src: FloatArray, angleRad: Double, scale: Double, tx: Double, ty: Double): FloatArray {
        val c = cos(angleRad)
        val s = sin(angleRad)
        return FloatArray(src.size) { i ->
            val x = src[i - i % 2].toDouble()
            val y = src[i - i % 2 + 1].toDouble()
            if (i % 2 == 0) (tx + scale * (c * x - s * y)).toFloat() else (ty + scale * (s * x + c * y)).toFloat()
        }
    }

    @Test
    fun handFrameFollowsTheHand() {
        val hand = canonicalHand()
        val f = HandTrackMath.handFrame(hand)
        // Palm centre = mean of wrist and the four MCPs.
        near((0 - 40 - 12 + 16 + 40) / 5.0, f.centerX.toDouble(), 1e-4, "cx")
        near((0 - 95 - 100 - 96 - 86) / 5.0, f.centerY.toDouble(), 1e-4, "cy")
        // Size: 2 x max(|wrist - middle MCP|, |index MCP - pinky MCP| / 0.8).
        val palmLength = hypot(12.0, 100.0)
        val palmWidth = hypot(80.0, 9.0)
        near(2.0 * maxOf(palmLength, palmWidth / 0.8), f.size.toDouble(), 1e-3, "size")
        // Angle: wrist -> middle MCP (pointing up = -90 deg on screen, minus a small lean).
        near(atan2(-100.0, -12.0), f.angleRad.toDouble(), 1e-6, "angle")

        // Hand-local coordinates are invariant under moving, turning and scaling the hand.
        val moved = similarity(hand, 0.9, 1.7, 320.0, 210.0)
        val g = HandTrackMath.handFrame(moved)
        near(f.size * 1.7, g.size.toDouble(), 1e-2, "moved size")
        val spot = -20f to -150f
        val local = HandTrackMath.toHandLocal(f, spot.first, spot.second)
        val movedSpot = similarity(floatArrayOf(spot.first, spot.second), 0.9, 1.7, 320.0, 210.0)
        val back = HandTrackMath.fromHandLocal(g, local.first, local.second)
        near(movedSpot[0].toDouble(), back.first.toDouble(), 1e-2, "moved spot x")
        near(movedSpot[1].toDouble(), back.second.toDouble(), 1e-2, "moved spot y")
        // Round trip.
        val rt = HandTrackMath.toHandLocal(g, back.first, back.second)
        near(local.first.toDouble(), rt.first.toDouble(), 1e-5, "rt x")
        near(local.second.toDouble(), rt.second.toDouble(), 1e-5, "rt y")
    }

    @Test
    fun handSizeIsStableWhenThePalmTurns() {
        val hand = canonicalHand()
        val frontal = HandTrackMath.handFrame(hand).size
        // Palm turned edge-on: widths collapse, lengths stay.
        val edgeOn = FloatArray(42) { i -> if (i % 2 == 0) hand[i] * 0.2f else hand[i] }
        near(frontal.toDouble(), HandTrackMath.handFrame(edgeOn).size.toDouble(), frontal * 0.02, "edge-on size")
        // Hand pointing at the camera: lengths collapse, widths stay.
        val pointing = FloatArray(42) { i -> if (i % 2 == 1) hand[i] * 0.25f else hand[i] }
        val p = HandTrackMath.handFrame(pointing).size
        assertTrue(p > frontal * 0.85f && p < frontal * 1.1f, "pointing size $p vs frontal $frontal")
    }

    @Test
    fun nearestFingertipSnapsOnlyNearATip() {
        val hand = similarity(canonicalHand(), 0.3, 1.2, 200.0, 300.0)
        val f = HandTrackMath.handFrame(hand)
        val ix = hand[16]
        val iy = hand[17]
        assertEquals(ParticleAnchor.INDEX_TIP, HandTrackMath.nearestFingertip(hand, ix + 3f, iy - 2f))
        assertEquals(ParticleAnchor.THUMB_TIP, HandTrackMath.nearestFingertip(hand, hand[8], hand[9]))
        assertEquals(ParticleAnchor.PINKY_TIP, HandTrackMath.nearestFingertip(hand, hand[40], hand[41] + 0.1f * f.size))
        assertEquals(ParticleAnchor.POINT, HandTrackMath.nearestFingertip(hand, f.centerX, f.centerY))
        // Just outside the snap radius from the index tip, away from the other tips.
        val c = cos(f.angleRad.toDouble())
        val s = sin(f.angleRad.toDouble())
        val d = 0.19f * f.size
        val ox = (ix + c * d).toFloat()
        val oy = (iy + s * d).toFloat()
        assertEquals(ParticleAnchor.POINT, HandTrackMath.nearestFingertip(hand, ox, oy))
        // Anchor positions.
        val tip = HandTrackMath.anchorPosition(hand, ParticleAnchor.INDEX_TIP)
        assertEquals(ix, tip.first)
        assertEquals(iy, tip.second)
        val palm = HandTrackMath.anchorPosition(hand, ParticleAnchor.PALM_CENTER)
        assertEquals(f.centerX, palm.first)
        val local = HandTrackMath.toHandLocal(f, 210f, 280f)
        val spot = HandTrackMath.anchorPosition(hand, ParticleAnchor.POINT, local.first, local.second)
        near(210.0, spot.first.toDouble(), 1e-3, "point x")
        near(280.0, spot.second.toDouble(), 1e-3, "point y")
    }

    @Test
    fun pickPalmNearPointPrefersTheClickedHand() {
        val (boxes, scores) = rawTensors()
        val palms = HandTrackMath.detectPalms(boxes, scores, HandTrackMath.letterbox(640, 360))
        // Click on the second palm's centre.
        val p = palms[1]
        val idx = HandTrackMath.pickPalmNearPoint(palms, 640, 360, p.centerX * 640f, p.centerY * 360f)
        assertEquals(1, idx)
        // Far away from every palm.
        assertEquals(-1, HandTrackMath.pickPalmNearPoint(palms, 640, 360, 630f, 352f, 0.05f))
        // The landmark ROI of a detection contains the palm centre.
        val roi = HandTrackMath.detectionToRoi(p, 640, 360)
        assertTrue(roi.containsPx(p.centerX * 640.0, p.centerY * 360.0, 640, 360))
        val corners = roi.cornersPx(640, 360)
        near(roi.xCenter * 640, (corners[0] + corners[4]) / 2, 1e-9, "corner mid x")
    }

    /** An upright hand (fingers up) with its wrist at ([wx], [wy]): 21 landmarks in pixels, about 100 px long. */
    private fun uprightHand(wx: Float, wy: Float): FloatArray {
        val pts = floatArrayOf(
            0f, 0f,
            -18f, -10f, -28f, -22f, -34f, -32f, -40f, -42f,
            -14f, -50f, -15f, -64f, -15f, -74f, -15f, -84f,
            -2f, -52f, -2f, -68f, -2f, -80f, -2f, -92f,
            10f, -50f, 11f, -64f, 11f, -74f, 11f, -84f,
            20f, -46f, 23f, -56f, 24f, -64f, 25f, -72f
        )
        return FloatArray(pts.size) { i -> pts[i] + if (i % 2 == 0) wx else wy }
    }

    /** E2E-5: a fingertip at (or past) the border, or inside a hand that reaches past it, is not trusted. */
    @Test
    fun aPointAtTheFrameBorderIsNotTrusted() {
        val w = 640
        val h = 360
        fun clipped(px: FloatArray, anchor: ParticleAnchor): Boolean {
            val size = HandTrackMath.handFrame(px).size
            val (x, y) = HandTrackMath.anchorPosition(px, anchor)
            return HandTrackMath.anchorClippedAtBorder(px, w, h, x, y, size)
        }
        val inside = uprightHand(300f, 250f)
        assertTrue(!clipped(inside, ParticleAnchor.INDEX_TIP), "mão inteira no quadro")
        val size = HandTrackMath.handFrame(inside).size
        // The index tip (wrist + (-15, -84)) a few px from the right border: the landmark model extrapolates there.
        val tipNearRight = uprightHand(w + 15f - 0.05f * size, 250f)
        assertTrue(clipped(tipNearRight, ParticleAnchor.INDEX_TIP), "ponta a 5% da mão da borda")
        val tipPastRight = uprightHand(w + 30f, 250f)
        assertTrue(clipped(tipPastRight, ParticleAnchor.INDEX_TIP), "ponta fora do quadro")
        // The wrist below the frame, the fingertip well inside: a hand cut by the border is still followed.
        val wristOut = uprightHand(300f, h + 25f)
        assertTrue(!clipped(wristOut, ParticleAnchor.INDEX_TIP), "pulso fora, ponta dentro")
        // The fingers reach past the top border and the palm centre is within half a hand of it: not trusted.
        val fingersOut = uprightHand(300f, 60f)
        assertTrue(clipped(fingersOut, ParticleAnchor.PALM_CENTER), "dedos fora, palma perto da borda")
        // Bad numbers never count as a found point.
        assertTrue(HandTrackMath.anchorClippedAtBorder(inside, w, h, Float.NaN, 100f, size))
    }

    /** E2E-4: on a small flat hand the fingertips almost coincide; a click there follows the index, not the ring. */
    @Test
    fun coincidingFingertipsPreferTheIndex() {
        val hand = uprightHand(300f, 250f)
        val size = HandTrackMath.handFrame(hand).size
        // Move the middle tip onto the index tip, a hair closer to the click.
        val flat = hand.copyOf()
        flat[2 * 12] = hand[2 * 8] + 0.01f * size
        flat[2 * 12 + 1] = hand[2 * 8 + 1]
        val cx = hand[2 * 8] + 0.02f * size
        val cy = hand[2 * 8 + 1]
        assertEquals(ParticleAnchor.INDEX_TIP, HandTrackMath.nearestFingertip(flat, cx, cy))
        // As measured on pose_kb2 at the tracking size (index 0.085, middle 0.056, ring 0.024 hand sizes from a click on
        // the real index tip): the nearest tip is followed, as it is the one under the click (the index would sit 16 px off).
        val kb2 = hand.copyOf()
        val kx = hand[2 * 8] + 0.085f * size
        val ky = hand[2 * 8 + 1]
        kb2[2 * 16] = kx + 0.024f * size
        kb2[2 * 16 + 1] = ky
        kb2[2 * 12] = kx
        kb2[2 * 12 + 1] = ky + 0.056f * size
        assertEquals(ParticleAnchor.RING_TIP, HandTrackMath.nearestFingertip(kb2, kx, ky))
        // A click clearly on another fingertip still picks that one.
        assertEquals(ParticleAnchor.MIDDLE_TIP, HandTrackMath.nearestFingertip(hand, hand[2 * 12], hand[2 * 12 + 1]))
        assertEquals(ParticleAnchor.RING_TIP, HandTrackMath.nearestFingertip(hand, hand[2 * 16], hand[2 * 16 + 1]))
    }
}
