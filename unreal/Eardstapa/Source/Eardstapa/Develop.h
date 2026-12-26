#pragma once

#include <atomic>

#include "CoreMinimal.h"
#include "Math/RandomStream.h"
#include "Optics.h"

/** One feed of a camera, as HARIS asks for it: an entry of `cameras` in docs/companion.md. */
struct FWish
{
	FString Id;               // where its pictures go
	EStyle Style = EStyle::Ordinary;
	int32 Width = 960;
	int32 Height = 540;
	double Quality = 1;       // of the link: 1 is as good as it gets, towards 0 is coarse, blocky and sometimes torn
	double Rate = 0;          // the most pictures a second, or 0 for as many as there are
};

/** A feed on its way: how it is doing, and what the maker of its pictures remembers from one to the next. */
struct FFeed
{
	FWish Wish;               // game thread only
	double Next = 0;          // when its next picture is due, in seconds of real time

	std::atomic<int32> Flying = 0;  // sent, and not answered yet
	std::atomic<int32> Taken = 0;
	std::atomic<int32> Working = 0; // drawn, and not made into a picture yet

	FCriticalSection Making;  // the rest is for whichever thread makes the next picture
	int64 Number = 0;
	TArray<FColor> Last;      // the picture before, as the other end of the link has it
	FIntPoint LastSize = FIntPoint::ZeroValue;
	double Frozen = 0;        // until then nothing comes through
	FRandomStream Luck;
	int32 Made = 0;           // and of all of them:
	double Began = 0;
	double Bytes = 0;
	double Work = 0;          // seconds of a processor
	double Late = 0;          // seconds from being drawn to being sent
};

/** What the graphics card drew, before it is anybody's feed: colour, and in the fourth channel the heat, if some feed needs it. */
struct FNegative
{
	struct FTake
	{
		TSharedPtr<FFeed, ESPMode::ThreadSafe> Feed;
		FWish Wish;
	};
	TArray<FTake> Takes;
	FString From;             // where it was drawn from, as JSON fields
	double Drawn = 0;
	int64 Number = 0;
	double Dark = 0;          // outside, from 0 by day to 1 at night
	double Noise = 0;         // of the sensor, as FOptics has it
	TArray<FColor> Pixels;
	FIntPoint Size = FIntPoint::ZeroValue;
	std::atomic<float>* Light = nullptr; // gets how light it is, from 0 to 1
	TFunction<void(const TSharedPtr<FFeed, ESPMode::ThreadSafe>& Feed, const FString& Id, const FString& Body)> Send; // from any thread
};

/**
 * Makes the pictures of all feeds of one camera from what it drew once, on any thread. What a real feed goes through after
 * the lens: the sensor's noise, the style of the picture, and a link that has room for only so much.
 */
namespace Develop
{
	void All(FNegative& Negative);
}
