package com.example.core.backend

import com.example.core.model.FileNode
import com.example.core.model.SortField

object NaturalSort {
    fun compareNames(a: String, b: String): Int {
        var ia = 0
        var ib = 0
        val la = a.length
        val lb = b.length
        while (ia < la && ib < lb) {
            val ca = a[ia]
            val cb = b[ib]
            if (ca.isDigit() && cb.isDigit()) {
                var numEndA = ia
                while (numEndA < la && a[numEndA].isDigit()) numEndA++
                var numEndB = ib
                while (numEndB < lb && b[numEndB].isDigit()) numEndB++

                // Trim leading zeros for numeric magnitude comparison
                var nzA = ia
                while (nzA < numEndA && a[nzA] == '0') nzA++
                var nzB = ib
                while (nzB < numEndB && b[nzB] == '0') nzB++

                val lenA = numEndA - nzA
                val lenB = numEndB - nzB
                if (lenA != lenB) return lenA.compareTo(lenB)

                for (k in 0 until lenA) {
                    val d = a[nzA + k].compareTo(b[nzB + k])
                    if (d != 0) return d
                }

                // Tie-break by leading zero count
                val rawLenDiff = (numEndA - ia).compareTo(numEndB - ib)
                if (rawLenDiff != 0) return rawLenDiff

                ia = numEndA
                ib = numEndB
            } else {
                val d = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                if (d != 0) return d
                ia++
                ib++
            }
        }
        return (la - ia).compareTo(lb - ib)
    }

    fun sortNodes(
        nodes: List<FileNode>,
        field: SortField,
        ascending: Boolean,
        foldersFirst: Boolean
    ): List<FileNode> {
        val comparator = Comparator<FileNode> { n1, n2 ->
            if (foldersFirst && n1.isDirectory != n2.isDirectory) {
                return@Comparator if (n1.isDirectory) -1 else 1
            }
            val raw = when (field) {
                SortField.NAME -> compareNames(n1.name, n2.name)
                SortField.SIZE -> n1.size.compareTo(n2.size)
                SortField.MODIFIED -> n1.modified.compareTo(n2.modified)
                SortField.TYPE -> n1.mimeType.compareTo(n2.mimeType, ignoreCase = true)
                    .let { if (it == 0) compareNames(n1.name, n2.name) else it }
                SortField.ITEM_COUNT -> (n1.childCount ?: 0).compareTo(n2.childCount ?: 0)
                    .let { if (it == 0) compareNames(n1.name, n2.name) else it }
            }
            if (ascending) raw else -raw
        }
        return nodes.sortedWith(comparator)
    }
}
