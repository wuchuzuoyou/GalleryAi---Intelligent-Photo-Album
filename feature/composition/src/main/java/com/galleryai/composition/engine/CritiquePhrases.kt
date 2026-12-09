import kotlin.random.Random

/** 点评语料池:同一病灶每次随机抽取不同措辞,重复分析不重样。
 *  措辞走照片评议(photo critique)路数:直接、具体、指涉画面,不吐槽不客套。 */
object CritiquePhrases {

    private fun pick(list: List<String>, seed: Int): String = list[Random(seed).nextInt(list.size)]

    fun centeredWeak(seed: Int): List<String> = listOf(
        "主体端坐在正中央，画面因此四平八稳——也四平八稳得没有留下值得回味的层次。",
        "正中构图本身无罪，罪在四周没有经营出任何与中心呼应的东西，像一张登记照。",
        "50% 处的中心布局：信息齐全，但取景的语言缺席了。",
    ).let { listOf(pick(it, seed)) }

    fun placementWeak(seed: Int): List<String> = listOf(
        "主体悬在三分交点之外的空白处，视线落进去便再无着落，画面重心随之涣散。",
        "主体与任何一个视觉热点都不亲近，不上不下——既非刻意的留白，也非有效的呼应。",
        "主体安放的位置让画面缺少一个清晰的注视入口，第一眼抓不住要领。",
    ).let { listOf(pick(it, seed)) }

    fun boundaryWeak(seed: Int): List<String> = listOf(
        "画框边缘残留着被切一半的形体，视线每次扫过都会被绊一下。",
        "边缘的杂物挤进画面，成了比主体更响亮的噪音。",
        "取景时松了一寸，画框边缘便替你做了多余的陈述。",
    ).let { listOf(pick(it, seed)) }

    fun balanceWeak(seed: Int): List<String> = listOf(
        "画面重量一边倒，视觉天平没有支点，重心始终立不住。",
        "一侧拥挤一侧空旷，疏密关系没有被经营过，像一件没挂平的画。",
        "左右份量严重失衡，观众下意识想把画面扶正——这通常意味着构图还没完成。",
    ).let { listOf(pick(it, seed)) }

    fun isolationWeak(seed: Int): List<String> = listOf(
        "主体与背景缺乏分离度，轮廓融进环境，第一眼找不到主角在哪。",
        "前景、主体、背景挤在同一层，纵深没有展开，画面是平的。",
        "主体淹没在背景的纹理里，缺少一个干净的注视入口。",
    ).let { listOf(pick(it, seed)) }

    fun colorWeak(seed: Int): List<String> = listOf(
        "色块之间互不呼应，缺乏一个能把画面统一起来的主调。",
        "冷暖各自为政，色彩关系松散，没有形成秩序。",
        "配色没有主从——热闹归于热闹，不属于摄影。",
    ).let { listOf(pick(it, seed)) }

    fun nimaLow(nima: Float, seed: Int): List<String> = listOf(
        "美学评分 ${String.format("%.1f", nima)}/10——机器的判断冷静，也基本公允。",
        "美学评分 ${String.format("%.1f", nima)}/10，落在观感分布的尾部。",
        "${String.format("%.1f", nima)}/10：这个分数不刻薄，它只是诚实。",
    ).let { listOf(pick(it, seed)) }

    fun noStrength(seed: Int): List<String> = listOf(
        "六项指标里挑不出一处站得住的——这张照片的价值更多在记录，不在表达。",
        "优点栏暂付阙如。先解决曝光与主体，再谈风格不迟。",
        "硬要找一点：它完整地保存了按下快门那一刻的样子，仅此而已。",
    ).let { listOf(pick(it, seed)) }

    fun overExposed(v: Int): String = "平均亮度 $v%，高光成片溢出，亮部细节已无从谈起——曝光需要收。"
    fun underExposed(v: Int): String = "平均亮度 $v%，曝光明显不足，主体沉在阴影里，暗部信息所剩无几。"
    fun darkish(v: Int): String = "平均亮度 $v%，整体偏暗，阴影挤压了层次，画面显得沉闷。"

    fun manyFaces(n: Int): String = "画面里同时出现 $n 张面孔，注视点被摊薄，没有谁真正被看见。"
    fun edgeFace(): String = "面孔贴近画框边缘，裁切逼近面部，观感局促——退半步或换角度都能解。"

    fun verdict(overall: Int, failing: String, hasViableCrop: Boolean = false): String = when {
        overall >= 80 -> "${overall} 分。构图、光影与色彩在为同一个意图服务，这是一张经得起再看一眼的照片。"
        overall >= 68 -> "${overall} 分。整体成立，但离『好照片』还差一步更挑剔的取景与等待。" + if (failing.isNotEmpty()) "短处在于$failing。" else ""
        overall >= 55 -> "${overall} 分。画面忠实记录了眼前，尚未开始表达" + if (failing.isNotEmpty()) "——$failing 拖了后腿。" else "。"
        overall >= 42 -> if (hasViableCrop) {
            "${overall} 分。" + (if (failing.isNotEmpty()) "$failing 几项偏弱，" else "") + "原片重心较散，可参考下方推荐裁切重构画面。"
        } else {
            "${overall} 分。" + (if (failing.isNotEmpty()) "$failing 几项同时失守，" else "") + "画面失去了重心与秩序，建议重拍而不是修补。"
        }
        else -> if (hasViableCrop) {
            "${overall} 分。原片短板较明显，可先尝试下方裁切方案补救，条件允许建议重拍。"
        } else {
            "${overall} 分。这张照片目前提供的更多是快门声，而不是画面——它更接近一次失误的存档。"
        }
    }

    fun suggestion(seed: Int, fallback: String): String = fallback
}
