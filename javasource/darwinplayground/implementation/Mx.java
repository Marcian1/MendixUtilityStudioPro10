package darwinplayground.implementation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.List;

import com.mendix.core.Core;
import com.mendix.systemwideinterfaces.core.IContext;
import com.mendix.systemwideinterfaces.core.IMendixIdentifier;
import com.mendix.systemwideinterfaces.core.IMendixObject;

/** Small helpers around the Core API. Entities and attributes are addressed by name. */
final class Mx {

	static final String M = "DarwinPlayground.";

	private Mx() {
	}

	static String str(IContext c, IMendixObject o, String name) {
		Object v = o.getValue(c, name);
		return v == null ? "" : v.toString();
	}

	static boolean bool(IContext c, IMendixObject o, String name) {
		return Boolean.TRUE.equals(o.getValue(c, name));
	}

	static int num(IContext c, IMendixObject o, String name, int fallback) {
		Object v = o.getValue(c, name);
		return v instanceof Number ? ((Number) v).intValue() : fallback;
	}

	static Date date(IContext c, IMendixObject o, String name) {
		return (Date) o.getValue(c, name);
	}

	static void set(IContext c, IMendixObject o, String name, Object value) {
		o.setValue(c, name, value);
	}

	/** Cuts to the attribute length; Mendix refuses longer values. */
	static String cut(String s, int max) {
		if (s == null) {
			return "";
		}
		return s.length() <= max ? s : s.substring(0, max - 1) + "…";
	}

	/** The rows (ParamRow, HeaderRow, FieldRow) of a request, in their order. */
	static List<IMendixObject> rows(IContext c, IMendixObject request, String entity) {
		List<IMendixObject> list = new ArrayList<>(Core.retrieveByPath(c, request, M + entity + "_Request"));
		list.sort(Comparator.comparingInt(o -> num(c, o, "Sort", 0)));
		return list;
	}

	static IMendixObject newRow(IContext c, IMendixObject request, String entity, int sort) {
		IMendixObject row = Core.instantiate(c, M + entity);
		set(c, row, "Sort", sort);
		set(c, row, M + entity + "_Request", request.getId());
		return row;
	}

	/** The object a single reference points to, or null. */
	static IMendixObject ref(IContext c, IMendixObject o, String association) throws Exception {
		Object id = o.getValue(c, M + association);
		return id == null ? null : Core.retrieveId(c, (IMendixIdentifier) id);
	}
}
