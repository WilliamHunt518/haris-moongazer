#pragma once

#include "CoreMinimal.h"

/**
 * Which moment of the mission is shown. HARIS moves things some ten times a second and is asked at other moments, so its news
 * comes unevenly. This runs evenly, just far enough behind that the next news is nearly always there before it is wanted:
 * vehicles then go from one place that HARIS gave to the next at the speed they really have.
 */
class FClock
{
public:
	/** The mission's time in the news that has just come, and how many times faster than real time it goes. */
	void News(double Time, double Rate);

	/** The moment to show in this frame, in the mission's time. */
	double Now(double Seconds);

	/** The mission's time at HARIS by now, as well as it can be known, and how fast it goes. */
	double Present() const;
	double Speed() const { return Rate; }

private:
	struct FNoted { double At; double Value; };
	static double Most(TArray<FNoted>& Of, double Now, double Keep);

	TArray<FNoted> Leads; // mission time less real time, of the last news: the greatest had the shortest way
	TArray<FNoted> Waits; // how far behind it would have had to be, for each of the last news to be in time
	double Lead = 0;
	double Behind = 0.3;  // real seconds
	double Last = -1;     // the newest mission time
	double Rate = 1;
	double Shown = 0;
	uint64 Frame = 0;
};
