package org.matrix.vector.fix;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.Adler32;

/**
 * Standalone pure-Java DEX injector and verifier for Vector's framework/vector.dex.
 *
 * Exit codes:
 *   0 - Patched successfully and wrote output DEX
 *   2 - Already fixed or target call already replaced (safe no-op)
 *   3 - Incompatible or unsupported DEX structure (safe no-op)
 *   1 - Usage / I/O error
 */
public final class VectorDexPatcher {

    private static final String TARGET_CLASS = "Lde/robv/android/xposed/XposedInit;";
    private static final String TARGET_METHOD = "cloneToXResources";
    private static final String TARGET_METHOD_PROTO =
            "(Lde/robv/android/xposed/XC_MethodHook$MethodHookParam;Ljava/lang/String;)Landroid/content/res/XResources;";
    private static final String SET_RESULT_CLASS = "Lde/robv/android/xposed/XC_MethodHook$MethodHookParam;";
    private static final String SET_RESULT_NAME = "setResult";
    private static final String SET_RESULT_PROTO = "(Ljava/lang/Object;)V";
    private static final String GET_OBJECT_FIELD_CLASS = "Lde/robv/android/xposed/XposedHelpers;";
    private static final String FIX_CLASS = "Lorg/matrix/vector/fix/XResourcesCallbacksFix;";
    private static final String FIX_METHOD = "applyResultAndCallbacks";
    private static final String FIX_METHOD_PROTO =
            "(Lde/robv/android/xposed/XC_MethodHook$MethodHookParam;Ljava/lang/Object;)V";

    private static final int EXIT_OK = 0;
    private static final int EXIT_ERROR = 1;
    private static final int EXIT_ALREADY_FIXED = 2;
    private static final int EXIT_INCOMPATIBLE = 3;

    // DEX map_item type codes
    private static final int TYPE_HEADER_ITEM = 0x0000;
    private static final int TYPE_STRING_ID_ITEM = 0x0001;
    private static final int TYPE_TYPE_ID_ITEM = 0x0002;
    private static final int TYPE_PROTO_ID_ITEM = 0x0003;
    private static final int TYPE_FIELD_ID_ITEM = 0x0004;
    private static final int TYPE_METHOD_ID_ITEM = 0x0005;
    private static final int TYPE_CLASS_DEF_ITEM = 0x0006;
    private static final int TYPE_MAP_LIST = 0x1000;
    private static final int TYPE_TYPE_LIST = 0x1001;
    private static final int TYPE_ANNOTATION_SET_REF_LIST = 0x1002;
    private static final int TYPE_ANNOTATION_SET_ITEM = 0x1003;
    private static final int TYPE_CLASS_DATA_ITEM = 0x2000;
    private static final int TYPE_CODE_ITEM = 0x2001;
    private static final int TYPE_STRING_DATA_ITEM = 0x2002;
    private static final int TYPE_DEBUG_INFO_ITEM = 0x2003;
    private static final int TYPE_ANNOTATION_ITEM = 0x2004;
    private static final int TYPE_ENCODED_ARRAY_ITEM = 0x2005;
    private static final int TYPE_ANNOTATIONS_DIRECTORY_ITEM = 0x2006;

    // Reference types embedded inside Dalvik bytecode
    private enum RefKind { NONE, STRING, STRING_JUMBO, TYPE, FIELD, METHOD }

    private static final int[] OP_WIDTH = new int[256];
    private static final RefKind[] OP_REF = new RefKind[256];

    static {
        Arrays.fill(OP_WIDTH, -1);
        Arrays.fill(OP_REF, RefKind.NONE);

        // 1-unit instructions without references
        int[] w1 = {
            0x00, 0x01, 0x04, 0x07, 0x0a, 0x0b, 0x0c, 0x0d, 0x0e, 0x0f,
            0x10, 0x11, 0x12, 0x1d, 0x1e, 0x21, 0x27, 0x28
        };
        for (int op : w1) OP_WIDTH[op] = 1;
        for (int op = 0x7b; op <= 0x8f; op++) OP_WIDTH[op] = 1;
        for (int op = 0xb0; op <= 0xcf; op++) OP_WIDTH[op] = 1;

        // 2-unit instructions without references
        int[] w2 = { 0x02, 0x05, 0x08, 0x13, 0x15, 0x16, 0x19, 0x29 };
        for (int op : w2) OP_WIDTH[op] = 2;
        for (int op = 0x2d; op <= 0x3d; op++) OP_WIDTH[op] = 2;
        for (int op = 0x44; op <= 0x51; op++) OP_WIDTH[op] = 2;
        for (int op = 0x90; op <= 0xaf; op++) OP_WIDTH[op] = 2;
        for (int op = 0xd0; op <= 0xe2; op++) OP_WIDTH[op] = 2;

        // 2-unit instructions with 16-bit IDs at +1
        OP_WIDTH[0x1a] = 2; OP_REF[0x1a] = RefKind.STRING;
        for (int op : new int[]{0x1c, 0x1f, 0x20, 0x22, 0x23}) {
            OP_WIDTH[op] = 2;
            OP_REF[op] = RefKind.TYPE;
        }
        for (int op = 0x52; op <= 0x6d; op++) {
            OP_WIDTH[op] = 2;
            OP_REF[op] = RefKind.FIELD;
        }

        // 3-unit instructions without references
        for (int op : new int[]{0x03, 0x06, 0x09, 0x14, 0x17, 0x26, 0x2a, 0x2b, 0x2c}) {
            OP_WIDTH[op] = 3;
        }

        // 3-unit const-string/jumbo (32-bit string ID at +1..+2)
        OP_WIDTH[0x1b] = 3; OP_REF[0x1b] = RefKind.STRING_JUMBO;

        // 3-unit instructions with 16-bit TYPE or METHOD IDs at +1
        OP_WIDTH[0x24] = 3; OP_REF[0x24] = RefKind.TYPE;
        OP_WIDTH[0x25] = 3; OP_REF[0x25] = RefKind.TYPE;
        for (int op = 0x6e; op <= 0x72; op++) {
            OP_WIDTH[op] = 3;
            OP_REF[op] = RefKind.METHOD;
        }
        for (int op = 0x74; op <= 0x78; op++) {
            OP_WIDTH[op] = 3;
            OP_REF[op] = RefKind.METHOD;
        }

        // 5-unit const-wide
        OP_WIDTH[0x18] = 5;
    }

    public static void main(String[] args) {
        if (args.length != 3) {
            System.err.println("Usage: VectorDexPatcher <stock_vector.dex> <fix_payload.dex> <output.dex>");
            System.exit(EXIT_ERROR);
        }
        try {
            int rc = patch(new File(args[0]), new File(args[1]), new File(args[2]));
            System.exit(rc);
        } catch (IncompatibleException e) {
            System.out.println("SKIP_INCOMPATIBLE: " + e.getMessage());
            System.exit(EXIT_INCOMPATIBLE);
        } catch (Throwable t) {
            System.err.println("PATCH_ERROR: " + t.getClass().getName() + ": " + t.getMessage());
            t.printStackTrace(System.err);
            System.exit(EXIT_ERROR);
        }
    }

    private static final class IncompatibleException extends Exception {
        IncompatibleException(String msg) { super(msg); }
    }

    // ---- Parsed DEX Model ----
    private static final class ProtoKey implements Comparable<ProtoKey> {
        final int retType;
        final int[] params;
        final String shorty;
        ProtoKey(int retType, int[] params, String shorty) {
            this.retType = retType;
            this.params = params;
            this.shorty = shorty;
        }
        @Override public int compareTo(ProtoKey o) {
            int c = Integer.compare(retType, o.retType);
            if (c != 0) return c;
            int min = Math.min(params.length, o.params.length);
            for (int i = 0; i < min; i++) {
                c = Integer.compare(params[i], o.params[i]);
                if (c != 0) return c;
            }
            return Integer.compare(params.length, o.params.length);
        }
        @Override public boolean equals(Object obj) {
            if (!(obj instanceof ProtoKey)) return false;
            ProtoKey o = (ProtoKey) obj;
            return retType == o.retType && Arrays.equals(params, o.params);
        }
        @Override public int hashCode() {
            return 31 * retType + Arrays.hashCode(params);
        }
    }

    private static final class FieldKey implements Comparable<FieldKey> {
        final int classIdx, typeIdx, nameIdx;
        FieldKey(int classIdx, int typeIdx, int nameIdx) {
            this.classIdx = classIdx;
            this.typeIdx = typeIdx;
            this.nameIdx = nameIdx;
        }
        @Override public int compareTo(FieldKey o) {
            int c = Integer.compare(classIdx, o.classIdx);
            if (c != 0) return c;
            c = Integer.compare(nameIdx, o.nameIdx);
            return c != 0 ? c : Integer.compare(typeIdx, o.typeIdx);
        }
        @Override public boolean equals(Object obj) {
            if (!(obj instanceof FieldKey)) return false;
            FieldKey o = (FieldKey) obj;
            return classIdx == o.classIdx && typeIdx == o.typeIdx && nameIdx == o.nameIdx;
        }
        @Override public int hashCode() {
            return Objects.hash(classIdx, typeIdx, nameIdx);
        }
    }

    private static final class MethodKey implements Comparable<MethodKey> {
        final int classIdx, protoIdx, nameIdx;
        MethodKey(int classIdx, int protoIdx, int nameIdx) {
            this.classIdx = classIdx;
            this.protoIdx = protoIdx;
            this.nameIdx = nameIdx;
        }
        @Override public int compareTo(MethodKey o) {
            int c = Integer.compare(classIdx, o.classIdx);
            if (c != 0) return c;
            c = Integer.compare(nameIdx, o.nameIdx);
            return c != 0 ? c : Integer.compare(protoIdx, o.protoIdx);
        }
        @Override public boolean equals(Object obj) {
            if (!(obj instanceof MethodKey)) return false;
            MethodKey o = (MethodKey) obj;
            return classIdx == o.classIdx && protoIdx == o.protoIdx && nameIdx == o.nameIdx;
        }
        @Override public int hashCode() {
            return Objects.hash(classIdx, protoIdx, nameIdx);
        }
    }

    private static final class DexFile {
        final byte[] raw;
        final ByteBuffer buf;
        final String version;
        final String[] strings;
        final byte[][] stringDataItems;
        final int[] typeStrings;
        final int[] protoShortyStr, protoRetType, protoParamsOff;
        final int[] fieldClass, fieldType, fieldName;
        final int[] methodClass, methodProto, methodName;
        final ClassDef[] classDefs;
        final Map<Integer, List<Integer>> mapSections = new LinkedHashMap<>();

        static final class ClassDef {
            final int classIdx, accessFlags, superclassIdx, interfacesOff, sourceFileIdx,
                      annotationsOff, classDataOff, staticValuesOff;
            ClassDef(int c, int a, int s, int i, int sf, int an, int cd, int sv) {
                classIdx = c; accessFlags = a; superclassIdx = s; interfacesOff = i;
                sourceFileIdx = sf; annotationsOff = an; classDataOff = cd; staticValuesOff = sv;
            }
        }

        DexFile(byte[] raw) throws IncompatibleException {
            this.raw = raw;
            this.buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
            if (raw.length < 112 || raw[0] != 'd' || raw[1] != 'e' || raw[2] != 'x' || raw[3] != '\n' || raw[7] != 0) {
                throw new IncompatibleException("Invalid DEX magic");
            }
            this.version = new String(raw, 4, 3);
            if (!"035".equals(version) && !"037".equals(version) && !"038".equals(version) && !"039".equals(version)) {
                throw new IncompatibleException("Unsupported DEX version: " + version);
            }
            if (buf.getInt(36) != 112 || buf.getInt(40) != 0x12345678) {
                throw new IncompatibleException("Unsupported DEX header or endianness");
            }
            if (buf.getInt(32) != raw.length) {
                throw new IncompatibleException("DEX file_size mismatch");
            }
            if (buf.getInt(44) != 0) {
                throw new IncompatibleException("Unsupported link section in DEX");
            }

            int strCount = buf.getInt(56), strOff = buf.getInt(60);
            int typeCount = buf.getInt(64), typeOff = buf.getInt(68);
            int protoCount = buf.getInt(72), protoOff = buf.getInt(76);
            int fieldCount = buf.getInt(80), fieldOff = buf.getInt(84);
            int methodCount = buf.getInt(88), methodOff = buf.getInt(92);
            int classCount = buf.getInt(96), classOff = buf.getInt(100);
            int mapOff = buf.getInt(52);

            this.strings = new String[strCount];
            this.stringDataItems = new byte[strCount][];
            for (int i = 0; i < strCount; i++) {
                int sOff = buf.getInt(strOff + i * 4);
                int[] p = { sOff };
                int utf16Len = readUleb(raw, p);
                int dataStart = sOff;
                while (raw[p[0]] != 0) p[0]++;
                p[0]++; // include trailing 0
                this.stringDataItems[i] = Arrays.copyOfRange(raw, dataStart, p[0]);
                this.strings[i] = decodeMutf8(raw, sOff);
            }

            this.typeStrings = new int[typeCount];
            for (int i = 0; i < typeCount; i++) {
                this.typeStrings[i] = buf.getInt(typeOff + i * 4);
            }

            this.protoShortyStr = new int[protoCount];
            this.protoRetType = new int[protoCount];
            this.protoParamsOff = new int[protoCount];
            for (int i = 0; i < protoCount; i++) {
                int o = protoOff + i * 12;
                protoShortyStr[i] = buf.getInt(o);
                protoRetType[i] = buf.getInt(o + 4);
                protoParamsOff[i] = buf.getInt(o + 8);
            }

            this.fieldClass = new int[fieldCount];
            this.fieldType = new int[fieldCount];
            this.fieldName = new int[fieldCount];
            for (int i = 0; i < fieldCount; i++) {
                int o = fieldOff + i * 8;
                fieldClass[i] = buf.getShort(o) & 0xFFFF;
                fieldType[i] = buf.getShort(o + 2) & 0xFFFF;
                fieldName[i] = buf.getInt(o + 4);
            }

            this.methodClass = new int[methodCount];
            this.methodProto = new int[methodCount];
            this.methodName = new int[methodCount];
            for (int i = 0; i < methodCount; i++) {
                int o = methodOff + i * 8;
                methodClass[i] = buf.getShort(o) & 0xFFFF;
                methodProto[i] = buf.getShort(o + 2) & 0xFFFF;
                methodName[i] = buf.getInt(o + 4);
            }

            this.classDefs = new ClassDef[classCount];
            for (int i = 0; i < classCount; i++) {
                int o = classOff + i * 32;
                classDefs[i] = new ClassDef(
                    buf.getInt(o), buf.getInt(o + 4), buf.getInt(o + 8), buf.getInt(o + 12),
                    buf.getInt(o + 16), buf.getInt(o + 20), buf.getInt(o + 24), buf.getInt(o + 28)
                );
            }

            int mapSize = buf.getInt(mapOff);
            for (int i = 0; i < mapSize; i++) {
                int o = mapOff + 4 + i * 12;
                int type = buf.getShort(o) & 0xFFFF;
                int size = buf.getInt(o + 4);
                int offset = buf.getInt(o + 8);
                if (!isSupportedMapType(type)) {
                    throw new IncompatibleException(String.format("Unsupported DEX map item type 0x%04x", type));
                }
                mapSections.put(type, Arrays.asList(size, offset));
            }
        }

        String typeDesc(int typeIdx) {
            return typeIdx == -1 ? null : strings[typeStrings[typeIdx]];
        }

        String protoDesc(int protoIdx) {
            StringBuilder sb = new StringBuilder("(");
            int pOff = protoParamsOff[protoIdx];
            if (pOff != 0) {
                int count = buf.getInt(pOff);
                for (int i = 0; i < count; i++) {
                    sb.append(typeDesc(buf.getShort(pOff + 4 + i * 2) & 0xFFFF));
                }
            }
            sb.append(')').append(typeDesc(protoRetType[protoIdx]));
            return sb.toString();
        }

        int[] readTypeList(int off) {
            if (off == 0) return new int[0];
            int count = buf.getInt(off);
            int[] res = new int[count];
            for (int i = 0; i < count; i++) {
                res[i] = buf.getShort(off + 4 + i * 2) & 0xFFFF;
            }
            return res;
        }
    }

    private static boolean isSupportedMapType(int t) {
        switch (t) {
            case TYPE_HEADER_ITEM:
            case TYPE_STRING_ID_ITEM:
            case TYPE_TYPE_ID_ITEM:
            case TYPE_PROTO_ID_ITEM:
            case TYPE_FIELD_ID_ITEM:
            case TYPE_METHOD_ID_ITEM:
            case TYPE_CLASS_DEF_ITEM:
            case TYPE_MAP_LIST:
            case TYPE_TYPE_LIST:
            case TYPE_ANNOTATION_SET_REF_LIST:
            case TYPE_ANNOTATION_SET_ITEM:
            case TYPE_CLASS_DATA_ITEM:
            case TYPE_CODE_ITEM:
            case TYPE_STRING_DATA_ITEM:
            case TYPE_DEBUG_INFO_ITEM:
            case TYPE_ANNOTATION_ITEM:
            case TYPE_ENCODED_ARRAY_ITEM:
            case TYPE_ANNOTATIONS_DIRECTORY_ITEM:
                return true;
            default:
                return false;
        }
    }

    // ---- Patch Entrypoint ----
    private static int patch(File stockFile, File fixFile, File outFile) throws Exception {
        DexFile stock = new DexFile(Files.readAllBytes(stockFile.toPath()));
        DexFile fix = new DexFile(Files.readAllBytes(fixFile.toPath()));

        // Check if already fixed or has XResourcesCallbacksFix
        for (DexFile.ClassDef cd : stock.classDefs) {
            if (FIX_CLASS.equals(stock.typeDesc(cd.classIdx))) {
                System.out.println("ALREADY_FIXED: " + FIX_CLASS + " is already present");
                return EXIT_ALREADY_FIXED;
            }
        }

        // Locate XposedInit.cloneToXResources and validate exact patch site
        TargetPatchSite site = findAndValidateTarget(stock);
        if (site.alreadyPatched) {
            System.out.println("ALREADY_FIXED: " + site.reason);
            return EXIT_ALREADY_FIXED;
        }

        // Locate payload class in fix_payload.dex (must have exactly 1 classDef)
        DexFile.ClassDef fixClassDef = null;
        for (DexFile.ClassDef cd : fix.classDefs) {
            if (FIX_CLASS.equals(fix.typeDesc(cd.classIdx))) {
                fixClassDef = cd;
                break;
            }
        }
        if (fixClassDef == null) {
            throw new IllegalStateException("Fix payload missing " + FIX_CLASS);
        }

        byte[] merged = mergeAndPatch(stock, fix, fixClassDef, site);
        File parent = outFile.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        try (FileOutputStream fos = new FileOutputStream(outFile)) {
            fos.write(merged);
        }
        System.out.println("PATCH_OK bytes=" + merged.length);
        return EXIT_OK;
    }

    private static final class TargetPatchSite {
        final int targetCodeOff;
        final int targetCallWordOffset; // word index inside insns[] of cloneToXResources
        final int regsWord; // second instruction word holding arg registers (p0=param, p1=xRes)
        final boolean alreadyPatched;
        final String reason;

        TargetPatchSite(int codeOff, int callWordOffset, int regsWord) {
            this.targetCodeOff = codeOff;
            this.targetCallWordOffset = callWordOffset;
            this.regsWord = regsWord;
            this.alreadyPatched = false;
            this.reason = null;
        }

        TargetPatchSite(boolean alreadyPatched, String reason) {
            this.targetCodeOff = -1;
            this.targetCallWordOffset = -1;
            this.regsWord = -1;
            this.alreadyPatched = alreadyPatched;
            this.reason = reason;
        }
    }

    private static TargetPatchSite findAndValidateTarget(DexFile stock) throws IncompatibleException {
        DexFile.ClassDef xposedInitDef = null;
        for (DexFile.ClassDef cd : stock.classDefs) {
            if (TARGET_CLASS.equals(stock.typeDesc(cd.classIdx))) {
                xposedInitDef = cd;
                break;
            }
        }
        if (xposedInitDef == null || xposedInitDef.classDataOff == 0) {
            throw new IncompatibleException("Missing " + TARGET_CLASS);
        }

        // Read class_data_item of XposedInit
        ClassData xposedInitData = ClassData.parse(stock.raw, xposedInitDef.classDataOff);
        int cloneCodeOff = -1;
        for (EncodedMethod m : xposedInitData.allMethods()) {
            String mName = stock.strings[stock.methodName[m.methodIdx]];
            if (TARGET_METHOD.equals(mName) && TARGET_METHOD_PROTO.equals(stock.protoDesc(stock.methodProto[m.methodIdx]))) {
                cloneCodeOff = m.codeOff;
                break;
            }
        }
        if (cloneCodeOff <= 0) {
            throw new IncompatibleException("Missing " + TARGET_CLASS + "." + TARGET_METHOD + TARGET_METHOD_PROTO);
        }

        int insnsSize = stock.buf.getInt(cloneCodeOff + 12);
        int insnsOff = cloneCodeOff + 16;

        // Scan instructions in cloneToXResources for invoke-virtual param.setResult(Object)
        int matchWord = -1;
        int matchRegs = 0;
        int matchCount = 0;
        boolean mentionsCallbacks = false;

        int i = 0;
        while (i < insnsSize) {
            int w0 = stock.buf.getShort(insnsOff + i * 2) & 0xFFFF;
            int width = instrWidth(stock.buf, insnsOff, i, w0);
            int op = w0 & 0xFF;

            if (op == 0x1a) { // const-string
                int strIdx = stock.buf.getShort(insnsOff + (i + 1) * 2) & 0xFFFF;
                if ("mCallbacks".equals(stock.strings[strIdx])) {
                    mentionsCallbacks = true;
                }
            } else if (op == 0x6e || op == 0x71) { // invoke-virtual or invoke-static
                int mIdx = stock.buf.getShort(insnsOff + (i + 1) * 2) & 0xFFFF;
                String mCls = stock.typeDesc(stock.methodClass[mIdx]);
                String mName = stock.strings[stock.methodName[mIdx]];
                String mProto = stock.protoDesc(stock.methodProto[mIdx]);

                if (op == 0x6e && SET_RESULT_CLASS.equals(mCls) && SET_RESULT_NAME.equals(mName)
                        && SET_RESULT_PROTO.equals(mProto)) {
                    int regCount = (w0 >> 12) & 0xF;
                    if (regCount != 2) {
                        throw new IncompatibleException("Unexpected register count for setResult: " + regCount);
                    }
                    matchWord = i;
                    matchRegs = stock.buf.getShort(insnsOff + (i + 2) * 2) & 0xFFFF;
                    matchCount++;
                } else if (op == 0x71 && mName.contains("Callbacks")) {
                    mentionsCallbacks = true;
                }
            }
            i += width;
        }

        if (matchCount == 0 && mentionsCallbacks) {
            return new TargetPatchSite(true, "cloneToXResources appears to already handle mCallbacks upstream");
        }
        if (matchCount != 1) {
            throw new IncompatibleException("Expected 1 param.setResult call in cloneToXResources, found " + matchCount);
        }

        // Check XposedHelpers exists as expected
        boolean hasGetObjField = false;
        for (int m = 0; m < stock.methodClass.length; m++) {
            if (GET_OBJECT_FIELD_CLASS.equals(stock.typeDesc(stock.methodClass[m]))
                    && "getObjectField".equals(stock.strings[stock.methodName[m]])) {
                hasGetObjField = true;
                break;
            }
        }
        if (!hasGetObjField) {
            throw new IncompatibleException("XposedHelpers.getObjectField missing in DEX");
        }

        return new TargetPatchSite(cloneCodeOff, matchWord, matchRegs);
    }

    // ---- DEX Section Merging & Writing ----
    private static byte[] mergeAndPatch(DexFile stock, DexFile fix, DexFile.ClassDef fixClassDef, TargetPatchSite site)
            throws Exception {
        // 1. Collect & sort unique strings (Java String.compareTo == unsigned UTF-16 order)
        TreeMap<String, byte[]> strMap = new TreeMap<>();
        for (int i = 0; i < stock.strings.length; i++) {
            strMap.putIfAbsent(stock.strings[i], stock.stringDataItems[i]);
        }
        // Only pull strings referenced by fixClassDef (or all strings in tiny fix_payload.dex - fix_payload only has ~15 strings!)
        for (int i = 0; i < fix.strings.length; i++) {
            strMap.putIfAbsent(fix.strings[i], fix.stringDataItems[i]);
        }
        if (strMap.size() > 65535) {
            throw new IncompatibleException("Merged string_ids exceed 16-bit limit");
        }

        List<String> mergedStrings = new ArrayList<>(strMap.keySet());
        Map<String, Integer> strToNewIdx = new HashMap<>(mergedStrings.size() * 2);
        for (int i = 0; i < mergedStrings.size(); i++) {
            strToNewIdx.put(mergedStrings.get(i), i);
        }
        int[] stockStrMap = new int[stock.strings.length];
        for (int i = 0; i < stock.strings.length; i++) stockStrMap[i] = strToNewIdx.get(stock.strings[i]);
        int[] fixStrMap = new int[fix.strings.length];
        for (int i = 0; i < fix.strings.length; i++) fixStrMap[i] = strToNewIdx.get(fix.strings[i]);

        // 2. Collect & sort unique type_ids by new string index
        TreeSet<Integer> typeStrIndices = new TreeSet<>();
        for (int i = 0; i < stock.typeStrings.length; i++) typeStrIndices.add(stockStrMap[stock.typeStrings[i]]);
        for (int i = 0; i < fix.typeStrings.length; i++) typeStrIndices.add(fixStrMap[fix.typeStrings[i]]);
        if (typeStrIndices.size() > 65535) {
            throw new IncompatibleException("Merged type_ids exceed 65535");
        }
        List<Integer> mergedTypeStrs = new ArrayList<>(typeStrIndices);
        Map<Integer, Integer> typeStrToNewIdx = new HashMap<>(mergedTypeStrs.size() * 2);
        for (int i = 0; i < mergedTypeStrs.size(); i++) typeStrToNewIdx.put(mergedTypeStrs.get(i), i);

        int[] stockTypeMap = new int[stock.typeStrings.length];
        for (int i = 0; i < stock.typeStrings.length; i++) {
            stockTypeMap[i] = typeStrToNewIdx.get(stockStrMap[stock.typeStrings[i]]);
        }
        int[] fixTypeMap = new int[fix.typeStrings.length];
        for (int i = 0; i < fix.typeStrings.length; i++) {
            fixTypeMap[i] = typeStrToNewIdx.get(fixStrMap[fix.typeStrings[i]]);
        }

        // 3. Collect & sort unique proto_ids
        TreeMap<ProtoKey, Integer> protoSet = new TreeMap<>();
        ProtoKey[] stockProtos = new ProtoKey[stock.protoRetType.length];
        for (int i = 0; i < stockProtos.length; i++) {
            int ret = stockTypeMap[stock.protoRetType[i]];
            int[] rawParams = stock.readTypeList(stock.protoParamsOff[i]);
            int[] newParams = new int[rawParams.length];
            for (int j = 0; j < rawParams.length; j++) newParams[j] = stockTypeMap[rawParams[j]];
            ProtoKey pk = new ProtoKey(ret, newParams, stock.strings[stock.protoShortyStr[i]]);
            stockProtos[i] = pk;
            protoSet.putIfAbsent(pk, strToNewIdx.get(pk.shorty));
        }
        ProtoKey[] fixProtos = new ProtoKey[fix.protoRetType.length];
        for (int i = 0; i < fixProtos.length; i++) {
            int ret = fixTypeMap[fix.protoRetType[i]];
            int[] rawParams = fix.readTypeList(fix.protoParamsOff[i]);
            int[] newParams = new int[rawParams.length];
            for (int j = 0; j < rawParams.length; j++) newParams[j] = fixTypeMap[rawParams[j]];
            ProtoKey pk = new ProtoKey(ret, newParams, fix.strings[fix.protoShortyStr[i]]);
            fixProtos[i] = pk;
            protoSet.putIfAbsent(pk, strToNewIdx.get(pk.shorty));
        }
        if (protoSet.size() > 65535) {
            throw new IncompatibleException("Merged proto_ids exceed 65535");
        }
        List<ProtoKey> mergedProtos = new ArrayList<>(protoSet.keySet());
        Map<ProtoKey, Integer> protoToNewIdx = new HashMap<>(mergedProtos.size() * 2);
        for (int i = 0; i < mergedProtos.size(); i++) protoToNewIdx.put(mergedProtos.get(i), i);
        int[] stockProtoMap = new int[stockProtos.length];
        for (int i = 0; i < stockProtos.length; i++) stockProtoMap[i] = protoToNewIdx.get(stockProtos[i]);
        int[] fixProtoMap = new int[fixProtos.length];
        for (int i = 0; i < fixProtos.length; i++) fixProtoMap[i] = protoToNewIdx.get(fixProtos[i]);

        // 4. Collect & sort unique field_ids
        TreeSet<FieldKey> fieldSet = new TreeSet<>();
        FieldKey[] stockFields = new FieldKey[stock.fieldClass.length];
        for (int i = 0; i < stockFields.length; i++) {
            stockFields[i] = new FieldKey(stockTypeMap[stock.fieldClass[i]], stockTypeMap[stock.fieldType[i]],
                    stockStrMap[stock.fieldName[i]]);
            fieldSet.add(stockFields[i]);
        }
        FieldKey[] fixFields = new FieldKey[fix.fieldClass.length];
        for (int i = 0; i < fixFields.length; i++) {
            fixFields[i] = new FieldKey(fixTypeMap[fix.fieldClass[i]], fixTypeMap[fix.fieldType[i]],
                    fixStrMap[fix.fieldName[i]]);
            fieldSet.add(fixFields[i]);
        }
        List<FieldKey> mergedFields = new ArrayList<>(fieldSet);
        Map<FieldKey, Integer> fieldToNewIdx = new HashMap<>(mergedFields.size() * 2);
        for (int i = 0; i < mergedFields.size(); i++) fieldToNewIdx.put(mergedFields.get(i), i);
        int[] stockFieldMap = new int[stockFields.length];
        for (int i = 0; i < stockFields.length; i++) stockFieldMap[i] = fieldToNewIdx.get(stockFields[i]);
        int[] fixFieldMap = new int[fixFields.length];
        for (int i = 0; i < fixFields.length; i++) fixFieldMap[i] = fieldToNewIdx.get(fixFields[i]);

        // 5. Collect & sort unique method_ids
        TreeSet<MethodKey> methodSet = new TreeSet<>();
        MethodKey[] stockMethods = new MethodKey[stock.methodClass.length];
        for (int i = 0; i < stockMethods.length; i++) {
            stockMethods[i] = new MethodKey(stockTypeMap[stock.methodClass[i]], stockProtoMap[stock.methodProto[i]],
                    stockStrMap[stock.methodName[i]]);
            methodSet.add(stockMethods[i]);
        }
        MethodKey[] fixMethods = new MethodKey[fix.methodClass.length];
        for (int i = 0; i < fixMethods.length; i++) {
            fixMethods[i] = new MethodKey(fixTypeMap[fix.methodClass[i]], fixProtoMap[fix.methodProto[i]],
                    fixStrMap[fix.methodName[i]]);
            methodSet.add(fixMethods[i]);
        }
        if (methodSet.size() > 65535) {
            throw new IncompatibleException("Merged method_ids exceed 65535");
        }
        List<MethodKey> mergedMethods = new ArrayList<>(methodSet);
        Map<MethodKey, Integer> methodToNewIdx = new HashMap<>(mergedMethods.size() * 2);
        for (int i = 0; i < mergedMethods.size(); i++) methodToNewIdx.put(mergedMethods.get(i), i);
        int[] stockMethodMap = new int[stockMethods.length];
        for (int i = 0; i < stockMethods.length; i++) stockMethodMap[i] = methodToNewIdx.get(stockMethods[i]);
        int[] fixMethodMap = new int[fixMethods.length];
        for (int i = 0; i < fixMethods.length; i++) fixMethodMap[i] = methodToNewIdx.get(fixMethods[i]);

        // Locate new method_id of XResourcesCallbacksFix.applyResultAndCallbacks(param, Object)
        int fixTargetMethodIdx = -1;
        for (int i = 0; i < fix.methodClass.length; i++) {
            if (FIX_CLASS.equals(fix.typeDesc(fix.methodClass[i]))
                    && FIX_METHOD.equals(fix.strings[fix.methodName[i]])
                    && FIX_METHOD_PROTO.equals(fix.protoDesc(fix.methodProto[i]))) {
                fixTargetMethodIdx = fixMethodMap[i];
                break;
            }
        }
        if (fixTargetMethodIdx < 0) {
            throw new IllegalStateException("Fix payload missing " + FIX_METHOD);
        }

        // 6. Compute exact header sizes & fixed table offsets
        int classDefCount = stock.classDefs.length + 1; // +1 for XResourcesCallbacksFix
        int stringIdsOff = 112;
        int typeIdsOff = stringIdsOff + mergedStrings.size() * 4;
        int protoIdsOff = typeIdsOff + mergedTypeStrs.size() * 4;
        int fieldIdsOff = protoIdsOff + mergedProtos.size() * 12;
        int methodIdsOff = fieldIdsOff + mergedFields.size() * 8;
        int classDefsOff = methodIdsOff + mergedMethods.size() * 8;
        int dataOff = align4(classDefsOff + classDefCount * 32);

        DexWriter out = new DexWriter(dataOff);
        List<int[]> mapEntries = new ArrayList<>();

        // ---- DATA SECTION IN DAG ORDER ----

        // A. type_list (must be 4-byte aligned): collect unique parameter lists + stock/fix type lists
        out.align4();
        int typeListSecOff = out.pos();
        int typeListCount = 0;
        Map<Integer, Integer> stockTypeListMap = new HashMap<>();
        Map<Integer, Integer> fixTypeListMap = new HashMap<>();
        Map<IntArrayKey, Integer> protoParamOffMap = new HashMap<>();

        // Keep track of original stock type_list items
        for (int oldOff : scanStockItemOffsets(stock, TYPE_TYPE_LIST)) {
            int[] types = stock.readTypeList(oldOff);
            int[] remapped = new int[types.length];
            for (int j = 0; j < types.length; j++) remapped[j] = stockTypeMap[types[j]];
            out.align4();
            int newOff = out.pos();
            out.writeTypeList(remapped);
            stockTypeListMap.put(oldOff, newOff);
            protoParamOffMap.putIfAbsent(new IntArrayKey(remapped), newOff);
            typeListCount++;
        }
        // Any proto parameter type_list from fix_payload not already written
        for (ProtoKey pk : mergedProtos) {
            if (pk.params.length > 0) {
                IntArrayKey key = new IntArrayKey(pk.params);
                if (!protoParamOffMap.containsKey(key)) {
                    out.align4();
                    int newOff = out.pos();
                    out.writeTypeList(pk.params);
                    protoParamOffMap.put(key, newOff);
                    typeListCount++;
                }
            }
        }
        if (fixClassDef.interfacesOff != 0) {
            int[] types = fix.readTypeList(fixClassDef.interfacesOff);
            int[] remapped = new int[types.length];
            for (int j = 0; j < types.length; j++) remapped[j] = fixTypeMap[types[j]];
            out.align4();
            int newOff = out.pos();
            out.writeTypeList(remapped);
            fixTypeListMap.put(fixClassDef.interfacesOff, newOff);
            typeListCount++;
        }
        if (typeListCount > 0) mapEntries.add(new int[]{TYPE_TYPE_LIST, typeListCount, typeListSecOff});

        // B. string_data_item (unaligned)
        int strDataSecOff = out.pos();
        int[] mergedStrDataOffs = new int[mergedStrings.size()];
        for (int i = 0; i < mergedStrings.size(); i++) {
            mergedStrDataOffs[i] = out.pos();
            out.writeBytes(strMap.get(mergedStrings.get(i)));
        }
        mapEntries.add(new int[]{TYPE_STRING_DATA_ITEM, mergedStrings.size(), strDataSecOff});

        // C. debug_info_item (unaligned)
        Map<Integer, Integer> stockDebugMap = new HashMap<>();
        Map<Integer, Integer> fixDebugMap = new HashMap<>();
        List<Integer> stockDebugOffs = scanStockItemOffsets(stock, TYPE_DEBUG_INFO_ITEM);
        int fixDebugCount = 0;
        ClassData fixClassData = fixClassDef.classDataOff != 0
                ? ClassData.parse(fix.raw, fixClassDef.classDataOff) : new ClassData();
        Set<Integer> fixDebugOffs = new LinkedHashSet<>();
        for (EncodedMethod em : fixClassData.allMethods()) {
            if (em.codeOff != 0) {
                int dOff = fix.buf.getInt(em.codeOff + 8);
                if (dOff != 0) fixDebugOffs.add(dOff);
            }
        }
        int debugSecOff = out.pos();
        for (int oldOff : stockDebugOffs) {
            stockDebugMap.put(oldOff, out.pos());
            rewriteDebugInfo(stock.raw, oldOff, out, stockStrMap, stockTypeMap);
        }
        for (int oldOff : fixDebugOffs) {
            fixDebugMap.put(oldOff, out.pos());
            rewriteDebugInfo(fix.raw, oldOff, out, fixStrMap, fixTypeMap);
            fixDebugCount++;
        }
        int totalDebugCount = stockDebugOffs.size() + fixDebugCount;
        if (totalDebugCount > 0) mapEntries.add(new int[]{TYPE_DEBUG_INFO_ITEM, totalDebugCount, debugSecOff});

        // D. annotation_item (unaligned)
        Map<Integer, Integer> stockAnnMap = new HashMap<>();
        List<Integer> stockAnnOffs = scanStockItemOffsets(stock, TYPE_ANNOTATION_ITEM);
        if (!stockAnnOffs.isEmpty()) {
            int annSecOff = out.pos();
            for (int oldOff : stockAnnOffs) {
                stockAnnMap.put(oldOff, out.pos());
                int[] p = { oldOff };
                out.writeByte(stock.raw[p[0]++] & 0xFF); // visibility
                rewriteEncodedAnnotation(stock.raw, p, out, stockStrMap, stockTypeMap, stockFieldMap, stockMethodMap, stockProtoMap);
            }
            mapEntries.add(new int[]{TYPE_ANNOTATION_ITEM, stockAnnOffs.size(), annSecOff});
        }

        // E. annotation_set_item (4-byte aligned)
        Map<Integer, Integer> stockAnnSetMap = new HashMap<>();
        List<Integer> stockAnnSetOffs = scanStockItemOffsets(stock, TYPE_ANNOTATION_SET_ITEM);
        if (!stockAnnSetOffs.isEmpty()) {
            out.align4();
            int secOff = out.pos();
            for (int oldOff : stockAnnSetOffs) {
                out.align4();
                stockAnnSetMap.put(oldOff, out.pos());
                int count = stock.buf.getInt(oldOff);
                out.writeInt(count);
                for (int j = 0; j < count; j++) {
                    int entryOff = stock.buf.getInt(oldOff + 4 + j * 4);
                    out.writeInt(stockAnnMap.get(entryOff));
                }
            }
            mapEntries.add(new int[]{TYPE_ANNOTATION_SET_ITEM, stockAnnSetOffs.size(), secOff});
        }

        // F. annotation_set_ref_list (4-byte aligned)
        Map<Integer, Integer> stockAnnSetRefMap = new HashMap<>();
        List<Integer> stockAnnSetRefOffs = scanStockItemOffsets(stock, TYPE_ANNOTATION_SET_REF_LIST);
        if (!stockAnnSetRefOffs.isEmpty()) {
            out.align4();
            int secOff = out.pos();
            for (int oldOff : stockAnnSetRefOffs) {
                out.align4();
                stockAnnSetRefMap.put(oldOff, out.pos());
                int count = stock.buf.getInt(oldOff);
                out.writeInt(count);
                for (int j = 0; j < count; j++) {
                    int sOff = stock.buf.getInt(oldOff + 4 + j * 4);
                    out.writeInt(sOff == 0 ? 0 : stockAnnSetMap.get(sOff));
                }
            }
            mapEntries.add(new int[]{TYPE_ANNOTATION_SET_REF_LIST, stockAnnSetRefOffs.size(), secOff});
        }

        // G. encoded_array_item (unaligned)
        Map<Integer, Integer> stockEncArrMap = new HashMap<>();
        Map<Integer, Integer> fixEncArrMap = new HashMap<>();
        List<Integer> stockEncArrOffs = scanStockItemOffsets(stock, TYPE_ENCODED_ARRAY_ITEM);
        int fixStaticValuesOff = fixClassDef.staticValuesOff;
        int encArrTotal = stockEncArrOffs.size() + (fixStaticValuesOff != 0 ? 1 : 0);
        if (encArrTotal > 0) {
            int secOff = out.pos();
            for (int oldOff : stockEncArrOffs) {
                stockEncArrMap.put(oldOff, out.pos());
                int[] p = { oldOff };
                rewriteEncodedArray(stock.raw, p, out, stockStrMap, stockTypeMap, stockFieldMap, stockMethodMap, stockProtoMap);
            }
            if (fixStaticValuesOff != 0) {
                fixEncArrMap.put(fixStaticValuesOff, out.pos());
                int[] p = { fixStaticValuesOff };
                rewriteEncodedArray(fix.raw, p, out, fixStrMap, fixTypeMap, fixFieldMap, fixMethodMap, fixProtoMap);
            }
            mapEntries.add(new int[]{TYPE_ENCODED_ARRAY_ITEM, encArrTotal, secOff});
        }

        // H. annotations_directory_item (4-byte aligned)
        Map<Integer, Integer> stockAnnDirMap = new HashMap<>();
        List<Integer> stockAnnDirOffs = scanStockItemOffsets(stock, TYPE_ANNOTATIONS_DIRECTORY_ITEM);
        if (!stockAnnDirOffs.isEmpty()) {
            out.align4();
            int secOff = out.pos();
            for (int oldOff : stockAnnDirOffs) {
                out.align4();
                stockAnnDirMap.put(oldOff, out.pos());
                int clsAnn = stock.buf.getInt(oldOff);
                int fSz = stock.buf.getInt(oldOff + 4);
                int mSz = stock.buf.getInt(oldOff + 8);
                int pSz = stock.buf.getInt(oldOff + 12);
                out.writeInt(clsAnn == 0 ? 0 : stockAnnSetMap.get(clsAnn));
                out.writeInt(fSz);
                out.writeInt(mSz);
                out.writeInt(pSz);

                int ptr = oldOff + 16;
                List<int[]> fields = new ArrayList<>(fSz);
                for (int j = 0; j < fSz; j++) {
                    fields.add(new int[]{ stockFieldMap[stock.buf.getInt(ptr)], stockAnnSetMap.get(stock.buf.getInt(ptr + 4)) });
                    ptr += 8;
                }
                fields.sort(Comparator.comparingInt(a -> a[0]));
                for (int[] e : fields) { out.writeInt(e[0]); out.writeInt(e[1]); }

                List<int[]> methods = new ArrayList<>(mSz);
                for (int j = 0; j < mSz; j++) {
                    methods.add(new int[]{ stockMethodMap[stock.buf.getInt(ptr)], stockAnnSetMap.get(stock.buf.getInt(ptr + 4)) });
                    ptr += 8;
                }
                methods.sort(Comparator.comparingInt(a -> a[0]));
                for (int[] e : methods) { out.writeInt(e[0]); out.writeInt(e[1]); }

                List<int[]> params = new ArrayList<>(pSz);
                for (int j = 0; j < pSz; j++) {
                    params.add(new int[]{ stockMethodMap[stock.buf.getInt(ptr)], stockAnnSetRefMap.get(stock.buf.getInt(ptr + 4)) });
                    ptr += 8;
                }
                params.sort(Comparator.comparingInt(a -> a[0]));
                for (int[] e : params) { out.writeInt(e[0]); out.writeInt(e[1]); }
            }
            mapEntries.add(new int[]{TYPE_ANNOTATIONS_DIRECTORY_ITEM, stockAnnDirOffs.size(), secOff});
        }
        if (fixClassDef.annotationsOff != 0) {
            throw new IncompatibleException("Fix payload unexpectedly has annotations");
        }

        // I. code_item (4-byte aligned)
        Map<Integer, Integer> stockCodeMap = new HashMap<>();
        Map<Integer, Integer> fixCodeMap = new HashMap<>();
        List<Integer> stockCodeOffs = scanStockItemOffsets(stock, TYPE_CODE_ITEM);
        Set<Integer> fixCodeOffs = new LinkedHashSet<>();
        for (EncodedMethod em : fixClassData.allMethods()) {
            if (em.codeOff != 0) fixCodeOffs.add(em.codeOff);
        }
        out.align4();
        int codeSecOff = out.pos();
        for (int oldOff : stockCodeOffs) {
            out.align4();
            stockCodeMap.put(oldOff, out.pos());
            TargetPatchSite activeSite = (oldOff == site.targetCodeOff) ? site : null;
            rewriteCodeItem(stock, oldOff, out, stockStrMap, stockTypeMap, stockFieldMap, stockMethodMap,
                    stockDebugMap, activeSite, fixTargetMethodIdx);
        }
        for (int oldOff : fixCodeOffs) {
            out.align4();
            fixCodeMap.put(oldOff, out.pos());
            rewriteCodeItem(fix, oldOff, out, fixStrMap, fixTypeMap, fixFieldMap, fixMethodMap,
                    fixDebugMap, null, -1);
        }
        mapEntries.add(new int[]{TYPE_CODE_ITEM, stockCodeOffs.size() + fixCodeOffs.size(), codeSecOff});

        // J. class_data_item (unaligned)
        Map<Integer, Integer> stockClassDataMap = new HashMap<>();
        Map<Integer, Integer> fixClassDataMap = new HashMap<>();
        List<Integer> stockClassDataOffs = scanStockItemOffsets(stock, TYPE_CLASS_DATA_ITEM);
        int classDataSecOff = out.pos();
        for (int oldOff : stockClassDataOffs) {
            stockClassDataMap.put(oldOff, out.pos());
            ClassData cd = ClassData.parse(stock.raw, oldOff);
            cd.writeRemapped(out, stockFieldMap, stockMethodMap, stockCodeMap);
        }
        if (fixClassDef.classDataOff != 0) {
            fixClassDataMap.put(fixClassDef.classDataOff, out.pos());
            fixClassData.writeRemapped(out, fixFieldMap, fixMethodMap, fixCodeMap);
        }
        int totalClassData = stockClassDataOffs.size() + (fixClassDef.classDataOff != 0 ? 1 : 0);
        mapEntries.add(new int[]{TYPE_CLASS_DATA_ITEM, totalClassData, classDataSecOff});

        // K. map_list (4-byte aligned)
        out.align4();
        int mapOff = out.pos();
        List<int[]> allMaps = new ArrayList<>();
        allMaps.add(new int[]{TYPE_HEADER_ITEM, 1, 0});
        allMaps.add(new int[]{TYPE_STRING_ID_ITEM, mergedStrings.size(), stringIdsOff});
        allMaps.add(new int[]{TYPE_TYPE_ID_ITEM, mergedTypeStrs.size(), typeIdsOff});
        allMaps.add(new int[]{TYPE_PROTO_ID_ITEM, mergedProtos.size(), protoIdsOff});
        if (!mergedFields.isEmpty()) allMaps.add(new int[]{TYPE_FIELD_ID_ITEM, mergedFields.size(), fieldIdsOff});
        if (!mergedMethods.isEmpty()) allMaps.add(new int[]{TYPE_METHOD_ID_ITEM, mergedMethods.size(), methodIdsOff});
        allMaps.add(new int[]{TYPE_CLASS_DEF_ITEM, classDefCount, classDefsOff});
        allMaps.addAll(mapEntries);
        allMaps.add(new int[]{TYPE_MAP_LIST, 1, mapOff});
        allMaps.sort(Comparator.comparingInt(a -> a[2]));

        out.writeInt(allMaps.size());
        for (int[] e : allMaps) {
            out.writeShort(e[0]);
            out.writeShort(0);
            out.writeInt(e[1]);
            out.writeInt(e[2]);
        }

        // ---- ASSEMBLE FINAL DEX FILE ----
        byte[] dataSectionBytes = out.toByteArray();
        int totalFileSize = dataOff + dataSectionBytes.length;
        int totalDataSize = totalFileSize - dataOff;

        byte[] result = new byte[totalFileSize];
        ByteBuffer rb = ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN);

        // Copy data section starting at dataOff
        System.arraycopy(dataSectionBytes, 0, result, dataOff, dataSectionBytes.length);

        // Header
        System.arraycopy(("dex\n" + stock.version + "\0").getBytes(), 0, result, 0, 8);
        rb.putInt(32, totalFileSize);
        rb.putInt(36, 112);
        rb.putInt(40, 0x12345678);
        rb.putInt(44, 0);
        rb.putInt(48, 0);
        rb.putInt(52, mapOff);
        rb.putInt(56, mergedStrings.size()); rb.putInt(60, stringIdsOff);
        rb.putInt(64, mergedTypeStrs.size()); rb.putInt(68, typeIdsOff);
        rb.putInt(72, mergedProtos.size()); rb.putInt(76, protoIdsOff);
        rb.putInt(80, mergedFields.size()); rb.putInt(84, mergedFields.isEmpty() ? 0 : fieldIdsOff);
        rb.putInt(88, mergedMethods.size()); rb.putInt(92, mergedMethods.isEmpty() ? 0 : methodIdsOff);
        rb.putInt(96, classDefCount); rb.putInt(100, classDefsOff);
        rb.putInt(104, totalDataSize); rb.putInt(108, dataOff);

        // ID tables
        for (int i = 0; i < mergedStrings.size(); i++) {
            rb.putInt(stringIdsOff + i * 4, mergedStrDataOffs[i]);
        }
        for (int i = 0; i < mergedTypeStrs.size(); i++) {
            rb.putInt(typeIdsOff + i * 4, mergedTypeStrs.get(i));
        }
        for (int i = 0; i < mergedProtos.size(); i++) {
            ProtoKey pk = mergedProtos.get(i);
            int o = protoIdsOff + i * 12;
            rb.putInt(o, strToNewIdx.get(pk.shorty));
            rb.putInt(o + 4, pk.retType);
            rb.putInt(o + 8, pk.params.length == 0 ? 0 : protoParamOffMap.get(new IntArrayKey(pk.params)));
        }
        for (int i = 0; i < mergedFields.size(); i++) {
            FieldKey fk = mergedFields.get(i);
            int o = fieldIdsOff + i * 8;
            rb.putShort(o, (short) fk.classIdx);
            rb.putShort(o + 2, (short) fk.typeIdx);
            rb.putInt(o + 4, fk.nameIdx);
        }
        for (int i = 0; i < mergedMethods.size(); i++) {
            MethodKey mk = mergedMethods.get(i);
            int o = methodIdsOff + i * 8;
            rb.putShort(o, (short) mk.classIdx);
            rb.putShort(o + 2, (short) mk.protoIdx);
            rb.putInt(o + 4, mk.nameIdx);
        }

        // Class defs (preserve stock order + append XResourcesCallbacksFix)
        for (int i = 0; i < stock.classDefs.length; i++) {
            DexFile.ClassDef cd = stock.classDefs[i];
            int o = classDefsOff + i * 32;
            rb.putInt(o, stockTypeMap[cd.classIdx]);
            rb.putInt(o + 4, cd.accessFlags);
            rb.putInt(o + 8, cd.superclassIdx == -1 ? -1 : stockTypeMap[cd.superclassIdx]);
            rb.putInt(o + 12, cd.interfacesOff == 0 ? 0 : stockTypeListMap.get(cd.interfacesOff));
            rb.putInt(o + 16, cd.sourceFileIdx == -1 ? -1 : stockStrMap[cd.sourceFileIdx]);
            rb.putInt(o + 20, cd.annotationsOff == 0 ? 0 : stockAnnDirMap.get(cd.annotationsOff));
            rb.putInt(o + 24, cd.classDataOff == 0 ? 0 : stockClassDataMap.get(cd.classDataOff));
            rb.putInt(o + 28, cd.staticValuesOff == 0 ? 0 : stockEncArrMap.get(cd.staticValuesOff));
        }
        int fo = classDefsOff + stock.classDefs.length * 32;
        rb.putInt(fo, fixTypeMap[fixClassDef.classIdx]);
        rb.putInt(fo + 4, fixClassDef.accessFlags);
        rb.putInt(fo + 8, fixClassDef.superclassIdx == -1 ? -1 : fixTypeMap[fixClassDef.superclassIdx]);
        rb.putInt(fo + 12, fixClassDef.interfacesOff == 0 ? 0 : fixTypeListMap.get(fixClassDef.interfacesOff));
        rb.putInt(fo + 16, fixClassDef.sourceFileIdx == -1 ? -1 : fixStrMap[fixClassDef.sourceFileIdx]);
        rb.putInt(fo + 20, 0);
        rb.putInt(fo + 24, fixClassDef.classDataOff == 0 ? 0 : fixClassDataMap.get(fixClassDef.classDataOff));
        rb.putInt(fo + 28, fixClassDef.staticValuesOff == 0 ? 0 : fixEncArrMap.get(fixClassDef.staticValuesOff));

        // Update SHA-1 signature (bytes 12..32 covering bytes 32..end) and Adler32 checksum (bytes 8..12 covering 12..end)
        MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
        sha1.update(result, 32, totalFileSize - 32);
        System.arraycopy(sha1.digest(), 0, result, 12, 20);

        Adler32 adler = new Adler32();
        adler.update(result, 12, totalFileSize - 12);
        rb.putInt(8, (int) adler.getValue());

        return result;
    }

    // ---- Section Item Scanners ----
    private static List<Integer> scanStockItemOffsets(DexFile dex, int mapType) throws IncompatibleException {
        List<Integer> info = dex.mapSections.get(mapType);
        if (info == null) return Collections.emptyList();
        int count = info.get(0);
        int startOff = info.get(1);
        List<Integer> res = new ArrayList<>(count);
        int pos = startOff;
        for (int i = 0; i < count; i++) {
            switch (mapType) {
                case TYPE_TYPE_LIST: {
                    pos = align4(pos);
                    res.add(pos);
                    int sz = dex.buf.getInt(pos);
                    pos += 4 + sz * 2;
                    break;
                }
                case TYPE_ANNOTATION_SET_REF_LIST: {
                    pos = align4(pos);
                    res.add(pos);
                    int sz = dex.buf.getInt(pos);
                    pos += 4 + sz * 4;
                    break;
                }
                case TYPE_ANNOTATION_SET_ITEM: {
                    pos = align4(pos);
                    res.add(pos);
                    int sz = dex.buf.getInt(pos);
                    pos += 4 + sz * 4;
                    break;
                }
                case TYPE_DEBUG_INFO_ITEM: {
                    res.add(pos);
                    pos = skipDebugInfo(dex.raw, pos);
                    break;
                }
                case TYPE_ANNOTATION_ITEM: {
                    res.add(pos);
                    int[] p = { pos + 1 };
                    skipEncodedAnnotation(dex.raw, p);
                    pos = p[0];
                    break;
                }
                case TYPE_ENCODED_ARRAY_ITEM: {
                    res.add(pos);
                    int[] p = { pos };
                    skipEncodedArray(dex.raw, p);
                    pos = p[0];
                    break;
                }
                case TYPE_ANNOTATIONS_DIRECTORY_ITEM: {
                    pos = align4(pos);
                    res.add(pos);
                    int fSz = dex.buf.getInt(pos + 4);
                    int mSz = dex.buf.getInt(pos + 8);
                    int pSz = dex.buf.getInt(pos + 12);
                    pos += 16 + (fSz + mSz + pSz) * 8;
                    break;
                }
                case TYPE_CODE_ITEM: {
                    pos = align4(pos);
                    res.add(pos);
                    pos = skipCodeItem(dex.raw, dex.buf, pos);
                    break;
                }
                case TYPE_CLASS_DATA_ITEM: {
                    res.add(pos);
                    pos = skipClassData(dex.raw, pos);
                    break;
                }
                default:
                    throw new IncompatibleException("Unhandled mapType " + mapType);
            }
        }
        return res;
    }

    // ---- Low-level Item Parsers / Rewriters ----
    private static int instrWidth(ByteBuffer buf, int insnsOff, int wordIdx, int w0) throws IncompatibleException {
        if (w0 == 0x0100) { // packed-switch-payload
            int sz = buf.getShort(insnsOff + (wordIdx + 1) * 2) & 0xFFFF;
            return sz * 2 + 4;
        } else if (w0 == 0x0200) { // sparse-switch-payload
            int sz = buf.getShort(insnsOff + (wordIdx + 1) * 2) & 0xFFFF;
            return sz * 4 + 2;
        } else if (w0 == 0x0300) { // fill-array-data-payload
            int elemW = buf.getShort(insnsOff + (wordIdx + 1) * 2) & 0xFFFF;
            int cnt = (buf.getShort(insnsOff + (wordIdx + 2) * 2) & 0xFFFF)
                    | ((buf.getShort(insnsOff + (wordIdx + 3) * 2) & 0xFFFF) << 16);
            return (int) (((long) cnt * elemW + 1L) / 2L) + 4;
        }
        int op = w0 & 0xFF;
        int width = OP_WIDTH[op];
        if (width < 0) {
            throw new IncompatibleException(String.format("Unsupported Dalvik opcode 0x%02x (word=0x%04x)", op, w0));
        }
        return width;
    }

    private static void rewriteCodeItem(
            DexFile src, int oldOff, DexWriter out,
            int[] strMap, int[] typeMap, int[] fieldMap, int[] methodMap,
            Map<Integer, Integer> debugMap,
            TargetPatchSite patchSite, int fixTargetMethodIdx) throws IncompatibleException {

        int regsSize = src.buf.getShort(oldOff) & 0xFFFF;
        int insSize = src.buf.getShort(oldOff + 2) & 0xFFFF;
        int outsSize = src.buf.getShort(oldOff + 4) & 0xFFFF;
        int triesSize = src.buf.getShort(oldOff + 6) & 0xFFFF;
        int debugOff = src.buf.getInt(oldOff + 8);
        int insnsSize = src.buf.getInt(oldOff + 12);

        out.writeShort(regsSize);
        out.writeShort(insSize);
        out.writeShort(outsSize);
        out.writeShort(triesSize);
        out.writeInt(debugOff == 0 ? 0 : debugMap.get(debugOff));
        out.writeInt(insnsSize);

        int insnsOff = oldOff + 16;
        int i = 0;
        while (i < insnsSize) {
            int w0 = src.buf.getShort(insnsOff + i * 2) & 0xFFFF;
            int width = instrWidth(src.buf, insnsOff, i, w0);

            if (patchSite != null && i == patchSite.targetCallWordOffset) {
                // Swap invoke-virtual {vP, vR}, param.setResult(xRes) -> invoke-static {vP, vR}, XResourcesCallbacksFix.applyResultAndCallbacks(param, xRes)
                out.writeShort((w0 & 0xFF00) | 0x71);
                out.writeShort(fixTargetMethodIdx);
                out.writeShort(patchSite.regsWord);
            } else if ((w0 == 0x0100 || w0 == 0x0200 || w0 == 0x0300) || OP_REF[w0 & 0xFF] == RefKind.NONE) {
                for (int k = 0; k < width; k++) {
                    out.writeShort(src.buf.getShort(insnsOff + (i + k) * 2) & 0xFFFF);
                }
            } else {
                RefKind kind = OP_REF[w0 & 0xFF];
                out.writeShort(w0);
                if (kind == RefKind.STRING_JUMBO) {
                    int sIdx = src.buf.getInt(insnsOff + (i + 1) * 2);
                    out.writeInt(strMap[sIdx]);
                } else {
                    int idx = src.buf.getShort(insnsOff + (i + 1) * 2) & 0xFFFF;
                    int mapped;
                    switch (kind) {
                        case STRING: mapped = strMap[idx]; break;
                        case TYPE: mapped = typeMap[idx]; break;
                        case FIELD: mapped = fieldMap[idx]; break;
                        case METHOD: mapped = methodMap[idx]; break;
                        default: throw new IllegalStateException();
                    }
                    out.writeShort(mapped);
                    for (int k = 2; k < width; k++) {
                        out.writeShort(src.buf.getShort(insnsOff + (i + k) * 2) & 0xFFFF);
                    }
                }
            }
            i += width;
        }

        if (triesSize > 0) {
            if ((insnsSize & 1) != 0) {
                out.writeShort(0); // alignment padding
            }
            int triesOff = insnsOff + insnsSize * 2 + ((insnsSize & 1) != 0 ? 2 : 0);
            out.writeBytes(src.raw, triesOff, triesSize * 8);

            int[] p = { triesOff + triesSize * 8 };
            int handlerListSize = readUleb(src.raw, p);
            out.writeUleb(handlerListSize);
            for (int h = 0; h < handlerListSize; h++) {
                int sCount = readSleb(src.raw, p);
                out.writeSleb(sCount);
                int pairs = Math.abs(sCount);
                for (int c = 0; c < pairs; c++) {
                    int tIdx = readUleb(src.raw, p);
                    int addr = readUleb(src.raw, p);
                    out.writeUleb(typeMap[tIdx]);
                    out.writeUleb(addr);
                }
                if (sCount <= 0) {
                    out.writeUleb(readUleb(src.raw, p)); // catch-all addr
                }
            }
        }
    }

    private static int skipCodeItem(byte[] raw, ByteBuffer buf, int off) {
        int triesSize = buf.getShort(off + 6) & 0xFFFF;
        int insnsSize = buf.getInt(off + 12);
        int end = off + 16 + insnsSize * 2;
        if (triesSize > 0) {
            if ((insnsSize & 1) != 0) end += 2;
            end += triesSize * 8;
            int[] p = { end };
            int handlerListSize = readUleb(raw, p);
            for (int h = 0; h < handlerListSize; h++) {
                int sCount = readSleb(raw, p);
                int pairs = Math.abs(sCount);
                for (int c = 0; c < pairs; c++) {
                    readUleb(raw, p);
                    readUleb(raw, p);
                }
                if (sCount <= 0) readUleb(raw, p);
            }
            end = p[0];
        }
        return end;
    }

    private static void rewriteDebugInfo(byte[] raw, int off, DexWriter out, int[] strMap, int[] typeMap) {
        int[] p = { off };
        out.writeUleb(readUleb(raw, p)); // line_start
        int paramsSize = readUleb(raw, p);
        out.writeUleb(paramsSize);
        for (int i = 0; i < paramsSize; i++) {
            int pStrP1 = readUleb(raw, p);
            out.writeUleb(pStrP1 == 0 ? 0 : (strMap[pStrP1 - 1] + 1));
        }
        while (true) {
            int op = raw[p[0]++] & 0xFF;
            out.writeByte(op);
            switch (op) {
                case 0x00: // DBG_END_SEQUENCE
                    return;
                case 0x01: // DBG_ADVANCE_PC
                    out.writeUleb(readUleb(raw, p));
                    break;
                case 0x02: // DBG_ADVANCE_LINE
                    out.writeSleb(readSleb(raw, p));
                    break;
                case 0x03: // DBG_START_LOCAL
                case 0x04: { // DBG_START_LOCAL_EXTENDED
                    out.writeUleb(readUleb(raw, p)); // register_num
                    int n = readUleb(raw, p);
                    out.writeUleb(n == 0 ? 0 : (strMap[n - 1] + 1));
                    int t = readUleb(raw, p);
                    out.writeUleb(t == 0 ? 0 : (typeMap[t - 1] + 1));
                    if (op == 0x04) {
                        int s = readUleb(raw, p);
                        out.writeUleb(s == 0 ? 0 : (strMap[s - 1] + 1));
                    }
                    break;
                }
                case 0x05: // DBG_END_LOCAL
                case 0x06: // DBG_RESTART_LOCAL
                    out.writeUleb(readUleb(raw, p));
                    break;
                case 0x07: // DBG_SET_PROLOGUE_END
                case 0x08: // DBG_SET_EPILOGUE_BEGIN
                    break;
                case 0x09: { // DBG_SET_FILE
                    int n = readUleb(raw, p);
                    out.writeUleb(n == 0 ? 0 : (strMap[n - 1] + 1));
                    break;
                }
                default: // special opcodes 0x0a..0xff
                    break;
            }
        }
    }

    private static int skipDebugInfo(byte[] raw, int off) {
        int[] p = { off };
        readUleb(raw, p); // line_start
        int paramsSize = readUleb(raw, p);
        for (int i = 0; i < paramsSize; i++) readUleb(raw, p);
        while (true) {
            int op = raw[p[0]++] & 0xFF;
            switch (op) {
                case 0x00: return p[0];
                case 0x01: readUleb(raw, p); break;
                case 0x02: readSleb(raw, p); break;
                case 0x03:
                    readUleb(raw, p); readUleb(raw, p); readUleb(raw, p); break;
                case 0x04:
                    readUleb(raw, p); readUleb(raw, p); readUleb(raw, p); readUleb(raw, p); break;
                case 0x05:
                case 0x06: readUleb(raw, p); break;
                case 0x07:
                case 0x08: break;
                case 0x09: readUleb(raw, p); break;
                default: break;
            }
        }
    }

    private static void rewriteEncodedArray(
            byte[] raw, int[] p, DexWriter out,
            int[] strMap, int[] typeMap, int[] fieldMap, int[] methodMap, int[] protoMap)
            throws IncompatibleException {
        int size = readUleb(raw, p);
        out.writeUleb(size);
        for (int i = 0; i < size; i++) {
            rewriteEncodedValue(raw, p, out, strMap, typeMap, fieldMap, methodMap, protoMap);
        }
    }

    private static void skipEncodedArray(byte[] raw, int[] p) throws IncompatibleException {
        int size = readUleb(raw, p);
        for (int i = 0; i < size; i++) skipEncodedValue(raw, p);
    }

    private static void rewriteEncodedAnnotation(
            byte[] raw, int[] p, DexWriter out,
            int[] strMap, int[] typeMap, int[] fieldMap, int[] methodMap, int[] protoMap)
            throws IncompatibleException {
        int typeIdx = readUleb(raw, p);
        out.writeUleb(typeMap[typeIdx]);
        int size = readUleb(raw, p);
        out.writeUleb(size);

        List<AnnotationElement> elems = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            int nameIdx = strMap[readUleb(raw, p)];
            DexWriter tmp = new DexWriter(0);
            rewriteEncodedValue(raw, p, tmp, strMap, typeMap, fieldMap, methodMap, protoMap);
            elems.add(new AnnotationElement(nameIdx, tmp.toByteArray()));
        }
        elems.sort(Comparator.comparingInt(e -> e.nameIdx));
        for (AnnotationElement e : elems) {
            out.writeUleb(e.nameIdx);
            out.writeBytes(e.valueBytes);
        }
    }

    private static final class AnnotationElement {
        final int nameIdx;
        final byte[] valueBytes;
        AnnotationElement(int n, byte[] v) { nameIdx = n; valueBytes = v; }
    }

    private static void skipEncodedAnnotation(byte[] raw, int[] p) throws IncompatibleException {
        readUleb(raw, p); // type_idx
        int size = readUleb(raw, p);
        for (int i = 0; i < size; i++) {
            readUleb(raw, p); // name_idx
            skipEncodedValue(raw, p);
        }
    }

    private static void rewriteEncodedValue(
            byte[] raw, int[] p, DexWriter out,
            int[] strMap, int[] typeMap, int[] fieldMap, int[] methodMap, int[] protoMap)
            throws IncompatibleException {
        int tag = raw[p[0]++] & 0xFF;
        int valueType = tag & 0x1F;
        int valueArg = (tag >> 5) & 0x07;
        int len = valueArg + 1;

        switch (valueType) {
            case 0x17: // VALUE_STRING
                writeRemappedUintEncodedValue(out, valueType, strMap[readUintVar(raw, p, len)]);
                break;
            case 0x18: // VALUE_TYPE
                writeRemappedUintEncodedValue(out, valueType, typeMap[readUintVar(raw, p, len)]);
                break;
            case 0x19: // VALUE_FIELD
            case 0x1b: // VALUE_ENUM
                writeRemappedUintEncodedValue(out, valueType, fieldMap[readUintVar(raw, p, len)]);
                break;
            case 0x1a: // VALUE_METHOD
                writeRemappedUintEncodedValue(out, valueType, methodMap[readUintVar(raw, p, len)]);
                break;
            case 0x15: // VALUE_METHOD_TYPE
                writeRemappedUintEncodedValue(out, valueType, protoMap[readUintVar(raw, p, len)]);
                break;
            case 0x16: // VALUE_METHOD_HANDLE
                throw new IncompatibleException("VALUE_METHOD_HANDLE not supported");
            case 0x1c: // VALUE_ARRAY
                out.writeByte(tag);
                rewriteEncodedArray(raw, p, out, strMap, typeMap, fieldMap, methodMap, protoMap);
                break;
            case 0x1d: // VALUE_ANNOTATION
                out.writeByte(tag);
                rewriteEncodedAnnotation(raw, p, out, strMap, typeMap, fieldMap, methodMap, protoMap);
                break;
            case 0x1e: // VALUE_NULL
            case 0x1f: // VALUE_BOOLEAN
                out.writeByte(tag);
                break;
            default: { // primitives 0x00, 0x02, 0x03, 0x04, 0x06, 0x10, 0x11
                out.writeByte(tag);
                out.writeBytes(raw, p[0], len);
                p[0] += len;
                break;
            }
        }
    }

    private static void skipEncodedValue(byte[] raw, int[] p) throws IncompatibleException {
        int tag = raw[p[0]++] & 0xFF;
        int valueType = tag & 0x1F;
        int len = ((tag >> 5) & 0x07) + 1;
        switch (valueType) {
            case 0x1c: skipEncodedArray(raw, p); break;
            case 0x1d: skipEncodedAnnotation(raw, p); break;
            case 0x1e:
            case 0x1f: break;
            case 0x16: throw new IncompatibleException("VALUE_METHOD_HANDLE not supported");
            default: p[0] += len; break;
        }
    }

    private static int readUintVar(byte[] raw, int[] p, int len) {
        int v = 0;
        for (int i = 0; i < len; i++) {
            v |= (raw[p[0]++] & 0xFF) << (i * 8);
        }
        return v;
    }

    private static void writeRemappedUintEncodedValue(DexWriter out, int valueType, int val) {
        int len = 1;
        int tmp = val >>> 8;
        while (tmp != 0) { len++; tmp >>>= 8; }
        out.writeByte(valueType | ((len - 1) << 5));
        for (int i = 0; i < len; i++) {
            out.writeByte((val >>> (i * 8)) & 0xFF);
        }
    }

    // ---- class_data_item ----
    private static final class EncodedField {
        final int fieldIdx, accessFlags;
        EncodedField(int f, int a) { fieldIdx = f; accessFlags = a; }
    }

    private static final class EncodedMethod {
        final int methodIdx, accessFlags, codeOff;
        EncodedMethod(int m, int a, int c) { methodIdx = m; accessFlags = a; codeOff = c; }
    }

    private static final class ClassData {
        final List<EncodedField> staticFields = new ArrayList<>();
        final List<EncodedField> instanceFields = new ArrayList<>();
        final List<EncodedMethod> directMethods = new ArrayList<>();
        final List<EncodedMethod> virtualMethods = new ArrayList<>();

        List<EncodedMethod> allMethods() {
            List<EncodedMethod> all = new ArrayList<>(directMethods.size() + virtualMethods.size());
            all.addAll(directMethods);
            all.addAll(virtualMethods);
            return all;
        }

        static ClassData parse(byte[] raw, int off) {
            ClassData cd = new ClassData();
            int[] p = { off };
            int sf = readUleb(raw, p);
            int inf = readUleb(raw, p);
            int dm = readUleb(raw, p);
            int vm = readUleb(raw, p);
            readFields(raw, p, sf, cd.staticFields);
            readFields(raw, p, inf, cd.instanceFields);
            readMethods(raw, p, dm, cd.directMethods);
            readMethods(raw, p, vm, cd.virtualMethods);
            return cd;
        }

        private static void readFields(byte[] raw, int[] p, int n, List<EncodedField> list) {
            int idx = 0;
            for (int i = 0; i < n; i++) {
                idx += readUleb(raw, p);
                list.add(new EncodedField(idx, readUleb(raw, p)));
            }
        }

        private static void readMethods(byte[] raw, int[] p, int n, List<EncodedMethod> list) {
            int idx = 0;
            for (int i = 0; i < n; i++) {
                idx += readUleb(raw, p);
                list.add(new EncodedMethod(idx, readUleb(raw, p), readUleb(raw, p)));
            }
        }

        void writeRemapped(DexWriter out, int[] fieldMap, int[] methodMap, Map<Integer, Integer> codeMap) {
            out.writeUleb(staticFields.size());
            out.writeUleb(instanceFields.size());
            out.writeUleb(directMethods.size());
            out.writeUleb(virtualMethods.size());
            writeFields(out, staticFields, fieldMap);
            writeFields(out, instanceFields, fieldMap);
            writeMethods(out, directMethods, methodMap, codeMap);
            writeMethods(out, virtualMethods, methodMap, codeMap);
        }

        private static void writeFields(DexWriter out, List<EncodedField> src, int[] fieldMap) {
            List<EncodedField> sorted = new ArrayList<>(src.size());
            for (EncodedField ef : src) sorted.add(new EncodedField(fieldMap[ef.fieldIdx], ef.accessFlags));
            sorted.sort(Comparator.comparingInt(a -> a.fieldIdx));
            int prev = 0;
            for (EncodedField ef : sorted) {
                out.writeUleb(ef.fieldIdx - prev);
                out.writeUleb(ef.accessFlags);
                prev = ef.fieldIdx;
            }
        }

        private static void writeMethods(DexWriter out, List<EncodedMethod> src, int[] methodMap,
                                         Map<Integer, Integer> codeMap) {
            List<EncodedMethod> sorted = new ArrayList<>(src.size());
            for (EncodedMethod em : src) {
                sorted.add(new EncodedMethod(methodMap[em.methodIdx], em.accessFlags,
                        em.codeOff == 0 ? 0 : codeMap.get(em.codeOff)));
            }
            sorted.sort(Comparator.comparingInt(a -> a.methodIdx));
            int prev = 0;
            for (EncodedMethod em : sorted) {
                out.writeUleb(em.methodIdx - prev);
                out.writeUleb(em.accessFlags);
                out.writeUleb(em.codeOff);
                prev = em.methodIdx;
            }
        }
    }

    private static int skipClassData(byte[] raw, int off) {
        int[] p = { off };
        int sf = readUleb(raw, p), inf = readUleb(raw, p), dm = readUleb(raw, p), vm = readUleb(raw, p);
        for (int i = 0; i < sf + inf; i++) { readUleb(raw, p); readUleb(raw, p); }
        for (int i = 0; i < dm + vm; i++) { readUleb(raw, p); readUleb(raw, p); readUleb(raw, p); }
        return p[0];
    }

    // ---- Low-level Buffer / LEB128 Utilities ----
    private static final class IntArrayKey {
        final int[] a;
        IntArrayKey(int[] a) { this.a = a; }
        @Override public boolean equals(Object o) { return o instanceof IntArrayKey && Arrays.equals(a, ((IntArrayKey) o).a); }
        @Override public int hashCode() { return Arrays.hashCode(a); }
    }

    private static final class DexWriter {
        private final int baseOffset;
        private final ByteArrayOutputStream baos = new ByteArrayOutputStream(262144);
        DexWriter(int baseOffset) { this.baseOffset = baseOffset; }
        int pos() { return baseOffset + baos.size(); }
        void align4() {
            while ((pos() & 3) != 0) baos.write(0);
        }
        void writeByte(int b) { baos.write(b & 0xFF); }
        void writeBytes(byte[] b) { baos.write(b, 0, b.length); }
        void writeBytes(byte[] b, int off, int len) { baos.write(b, off, len); }
        void writeShort(int v) {
            baos.write(v & 0xFF);
            baos.write((v >> 8) & 0xFF);
        }
        void writeInt(int v) {
            baos.write(v & 0xFF);
            baos.write((v >> 8) & 0xFF);
            baos.write((v >> 16) & 0xFF);
            baos.write((v >> 24) & 0xFF);
        }
        void writeUleb(int v) {
            int val = v;
            do {
                int b = val & 0x7F;
                val >>>= 7;
                if (val != 0) b |= 0x80;
                baos.write(b);
            } while (val != 0);
        }
        void writeSleb(int v) {
            int val = v;
            boolean more = true;
            while (more) {
                int b = val & 0x7F;
                val >>= 7;
                if ((val == 0 && (b & 0x40) == 0) || (val == -1 && (b & 0x40) != 0)) {
                    more = false;
                } else {
                    b |= 0x80;
                }
                baos.write(b);
            }
        }
        void writeTypeList(int[] types) {
            writeInt(types.length);
            for (int t : types) writeShort(t);
        }
        byte[] toByteArray() { return baos.toByteArray(); }
    }

    private static int align4(int v) { return (v + 3) & ~3; }

    private static int readUleb(byte[] raw, int[] p) {
        int res = 0, shift = 0;
        while (true) {
            int b = raw[p[0]++] & 0xFF;
            res |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) return res;
            shift += 7;
        }
    }

    private static int readSleb(byte[] raw, int[] p) {
        int res = 0, shift = 0, b;
        do {
            b = raw[p[0]++] & 0xFF;
            res |= (b & 0x7F) << shift;
            shift += 7;
        } while ((b & 0x80) != 0);
        if (shift < 32 && (b & 0x40) != 0) res |= -(1 << shift);
        return res;
    }

    private static String decodeMutf8(byte[] raw, int off) throws IncompatibleException {
        int[] p = { off };
        int utf16Len = readUleb(raw, p);
        char[] out = new char[utf16Len];
        int o = 0, pos = p[0];
        while (true) {
            int a = raw[pos++] & 0xFF;
            if (a == 0) break;
            if (o >= utf16Len) throw new IncompatibleException("Malformed MUTF-8 string length");
            if (a < 0x80) {
                out[o++] = (char) a;
            } else if ((a & 0xE0) == 0xC0) {
                int b = raw[pos++] & 0xFF;
                out[o++] = (char) (((a & 0x1F) << 6) | (b & 0x3F));
            } else if ((a & 0xF0) == 0xE0) {
                int b = raw[pos++] & 0xFF;
                int c = raw[pos++] & 0xFF;
                out[o++] = (char) (((a & 0x0F) << 12) | ((b & 0x3F) << 6) | (c & 0x3F));
            } else {
                throw new IncompatibleException("Malformed MUTF-8 leading byte: " + a);
            }
        }
        return new String(out, 0, o);
    }
}
